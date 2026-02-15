package io.github.rastiehaiev.extensions

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.UNDEFINED_OFFSET
import org.jetbrains.kotlin.ir.builders.declarations.addBackingField
import org.jetbrains.kotlin.ir.builders.declarations.addDefaultGetter
import org.jetbrains.kotlin.ir.builders.declarations.addProperty
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irCallConstructor
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.createExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrBody
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrReturnImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.symbols.IrFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getPropertyGetter
import org.jetbrains.kotlin.ir.util.getValueArgument
import org.jetbrains.kotlin.ir.util.isAnnotationWithEqualFqName
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

class ProfilableCompilerIrExtension(private val configuration: CompilerConfiguration) : IrGenerationExtension {

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val logger = configuration.messageCollector
        val latencyRecorderContext = pluginContext.retrieveLatencyRecorderContext()
        if (latencyRecorderContext != null) {
            val transformer = ProfilableIrTransformer(logger, pluginContext, latencyRecorderContext)
            moduleFragment.transformChildrenVoid(transformer)
        }
    }

    private fun IrPluginContext.retrieveLatencyRecorderContext(): LatencyRecorderContext? {
        val logger = configuration.messageCollector
        val classSymbol = getSymbolOrNull(Metadata.classIdLatencyRecorder) ?: return run {
            logger.warn("Class symbol '${Metadata.classIdLatencyRecorder.asString()}' not found.")
            null
        }
        val constructorSymbol = classSymbol.constructors.firstOrNull() ?: return run {
            logger.warn("Constructor for class '${Metadata.classIdLatencyRecorder.asString()}' not found.")
            null
        }

        val functionRecordSymbol = classSymbol.functions.firstOrNull {
            it.owner.name == Metadata.nameFunctionRecord &&
                it.owner.valueParameters.size == 1
        } ?: return run {
            logger.warn(
                "Function '${Metadata.nameFunctionRecord.asString()}' " +
                    "in '${Metadata.classIdLatencyRecorder.asString()}' not found."
            )
            null
        }
        return LatencyRecorderContext(classSymbol, constructorSymbol, functionRecordSymbol)
    }

    private class ProfilableIrTransformer(
        @Suppress("unused")
        private val logger: MessageCollector,
        private val pluginContext: IrPluginContext,
        private val latencyRecorderContext: LatencyRecorderContext,
    ) : IrElementTransformerVoid() {

        override fun visitClass(declaration: IrClass): IrStatement {
            // For each class annotated with @Profilable
            val profilingProperties = declaration.getProfilingPropertiesIfAny()
            if (profilingProperties != null) {
                // Find all functions annotated with @ProfiledCall
                val profiledCalls = declaration.findFunctionsToProfile()
                if (profiledCalls.isNotEmpty()) {
                    val (metricName, group, source) = profilingProperties
                    // For each such function
                    profiledCalls.forEach { function ->
                        val operation = function.name.asString()
                        // Create property LatencyRecorder property with name $latencyRecorder$<functionName>
                        val latencyRecorderPropertyName =
                            declaration.addLatencyRecorderPropertyIfNotExists(metricName, group, source, operation)
                        // Modify the original function's body to record latency
                        function.body =
                            createModifiedFunctionBody(declaration, function, latencyRecorderPropertyName)
                    }
                }
            }
            return super.visitClass(declaration)
        }

        private fun IrClass.addLatencyRecorderPropertyIfNotExists(
            metricName: String,
            group: String,
            source: String,
            operation: String,
        ): String {
            val originalClass = this
            val factory = pluginContext.irFactory

            val propertyName = Name.identifier("${Metadata.nameLatencyRecorderProperty}$$operation")

            val existingProperty = originalClass.properties.find { it.name == propertyName }
            if (existingProperty == null) {
                val property = originalClass.addProperty {
                    name = propertyName
                    visibility = DescriptorVisibilities.PRIVATE
                    modality = Modality.FINAL
                }

                property.addBackingField {
                    type = latencyRecorderContext.classSymbol.defaultType
                    visibility = DescriptorVisibilities.PRIVATE
                }.apply {
                    initializer = factory.createExpressionBody(
                        with(irBuilder(originalClass.symbol)) {
                            irCallConstructor(latencyRecorderContext.constructorSymbol, typeArguments = emptyList()).apply {
                                putValueArgument(0, irString(metricName))
                                putValueArgument(1, irString(group))
                                putValueArgument(2, irString(source))
                                putValueArgument(3, irString(operation))
                            }
                        }
                    )
                }

                property.addDefaultGetter(originalClass, pluginContext.irBuiltIns)
            }
            return propertyName.asString()
        }

        private fun createModifiedFunctionBody(
            parentClass: IrClass,
            function: IrFunction,
            latencyRecorderPropertyName: String,
        ): IrBody? {
            val functionLambda = function.factory.buildFun {
                origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
                name = SpecialNames.ANONYMOUS
                visibility = DescriptorVisibilities.LOCAL
                modality = Modality.FINAL
                returnType = function.returnType
                isSuspend = false
            }.apply {
                parent = function
                body = function.body?.retargetReturns(from = function, to = this)
            }

            val lambda = IrFunctionExpressionImpl(
                startOffset = UNDEFINED_OFFSET,
                endOffset = UNDEFINED_OFFSET,
                type = kotlinFunction0Type(parameterizedWith = function.returnType),
                origin = IrStatementOrigin.LAMBDA,
                function = functionLambda,
            )

            val thisReceiver = function.dispatchReceiverParameter ?: error("Failed to get <this> receiver.")
            val latencyRecorderGetterSymbol = parentClass.symbol.getPropertyGetterOrError(latencyRecorderPropertyName)

            return irBuilder(function.symbol).irBlockBody {
                val latencyRecorderProperty = irCall(
                    callee = latencyRecorderGetterSymbol,
                    type = latencyRecorderContext.classSymbol.defaultType,
                ).apply {
                    origin = IrStatementOrigin.GET_PROPERTY
                    dispatchReceiver = irGet(thisReceiver, type = parentClass.symbol.defaultType)
                }

                val call = irCall(
                    callee = latencyRecorderContext.functionRecordSymbol,
                    type = function.returnType
                ).apply {
                    dispatchReceiver = latencyRecorderProperty

                    putTypeArgument(0, function.returnType)
                    putValueArgument(0, lambda)
                }
                +irReturn(call)
            }
        }

        private fun IrClass.getProfilingPropertiesIfAny(): Triple<String, String, String>? {
            val annotation =
                annotations.firstOrNull { it.isAnnotationWithEqualFqName(Metadata.fqNameAnnotationProfilable) }
                    ?: return null

            val declarationClassId = classId ?: return null
            val packageName = declarationClassId.packageFqName
            val groupAnnotationArgument = annotation.getValueArgument(Metadata.nameAnnotationMonitorableGroup)

            val metricName = packageName.toString().split(".").take(3).joinToString(".") + ".monitoring.latency"

            @Suppress("unchecked_cast")
            val group = (groupAnnotationArgument as? IrConst<String>)?.value ?: "general"
            val source = declarationClassId.shortClassName.toString()

            return Triple(metricName, group, source)
        }

        private fun IrClass.findFunctionsToProfile(): List<IrSimpleFunction> =
            functions.filter { func ->
                func.annotations.any { it.isAnnotationWithEqualFqName(Metadata.fqNameAnnotationProfiledCall) }
            }.toList()

        private fun IrBody.retargetReturns(from: IrFunction, to: IrFunction): IrBody {
            val tx = object : IrElementTransformerVoid() {
                override fun visitReturn(expression: IrReturn): IrExpression {
                    // For fake overrides/bridges, compare the owners, not just the symbols
                    val isFrom = expression.returnTargetSymbol.owner == from
                    val newTarget = if (isFrom) to.symbol else expression.returnTargetSymbol
                    return IrReturnImpl(
                        expression.startOffset, expression.endOffset,
                        expression.type,
                        newTarget,
                        expression.value.transform(this, null)
                    )
                }
            }
            return this.transform(tx, null)
        }

        private fun irBuilder(symbol: IrSymbol): DeclarationIrBuilder =
            DeclarationIrBuilder(pluginContext, symbol, symbol.owner.startOffset, symbol.owner.endOffset)

        private fun IrClassSymbol.getPropertyGetterOrError(name: String): IrSimpleFunctionSymbol =
            this.getPropertyGetter(name) ?: error("Getter for property '$name' not found.")

        private fun kotlinFunction0Type(parameterizedWith: IrType): IrType {
            return pluginContext.getSymbol(Metadata.classIdFunction0).typeWith(parameterizedWith)
        }
    }

    private object Metadata {
        val nameLatencyRecorderProperty: Name = Name.identifier("\$latencyRecorder")
        val nameAnnotationMonitorableGroup: Name = Name.identifier("group")
        val nameFunctionRecord: Name = Name.identifier("record")

        val fqNameAnnotationProfilable = FqName("io.github.rastiehaiev.Profilable")
        val fqNameAnnotationProfiledCall = FqName("io.github.rastiehaiev.ProfiledCall")

        val classIdLatencyRecorder: ClassId = ClassId(
            FqName("io.github.rastiehaiev"),
            Name.identifier("LatencyRecorder"),
        )
        val classIdFunction0 = ClassId(
            FqName("kotlin"),
            Name.identifier("Function0"),
        )
    }

    private class LatencyRecorderContext(
        val classSymbol: IrClassSymbol,
        val constructorSymbol: IrConstructorSymbol,
        val functionRecordSymbol: IrFunctionSymbol,
    )
}

fun IrPluginContext.getSymbol(classId: ClassId): IrClassSymbol =
    getSymbolOrNull(classId) ?: error("Class '$classId' not found")

fun IrPluginContext.getSymbolOrNull(classId: ClassId): IrClassSymbol? = referenceClass(classId)


@Suppress("unused")
private fun MessageCollector.warn(message: String) {
    report(CompilerMessageSeverity.WARNING, message, null)
}
