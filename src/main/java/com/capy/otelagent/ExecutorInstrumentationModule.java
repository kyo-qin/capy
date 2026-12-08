package com.capy.otelagent;

import io.opentelemetry.javaagent.extension.instrumentation.InstrumentationModule;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;

import static net.bytebuddy.matcher.ElementMatchers.isConstructor;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

public final class ExecutorInstrumentationModule extends InstrumentationModule {

    public ExecutorInstrumentationModule() {
        super("capy-pool-monitor");
    }

    @Override
    public List<TypeInstrumentation> typeInstrumentations() {
        return Arrays.asList(new ExecutorInstrumentation(), new WorkerInstrumentation());
    }

    @Override
    public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList("com.capy.otelagent.PoolRegistry", "com.capy.otelagent.PoolRegistry$PoolEntry");
    }

    public static final class ExecutorInstrumentation implements TypeInstrumentation {
        @Override
        public ElementMatcher<TypeDescription> typeMatcher() {
            return named("java.util.concurrent.ThreadPoolExecutor");
        }

        @Override
        public void transform(TypeTransformer transformer) {
            transformer.applyAdviceToMethod(isConstructor().and(takesArguments(7)),
                    ExecutorInstrumentationModule.class.getName() + "$ConstructorAdvice");
        }
    }

    public static final class WorkerInstrumentation implements TypeInstrumentation {
        @Override
        public ElementMatcher<TypeDescription> typeMatcher() {
            return named("java.util.concurrent.ThreadPoolExecutor$Worker");
        }

        @Override
        public void transform(TypeTransformer transformer) {
            transformer.applyAdviceToMethod(named("run").and(takesArguments(0)),
                    ExecutorInstrumentationModule.class.getName() + "$WorkerAdvice");
        }
    }

    public static final class ConstructorAdvice {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.This ThreadPoolExecutor executor) {
            PoolRegistry.add(executor);
        }
    }

    public static final class WorkerAdvice {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void enter(@Advice.FieldValue("this$0") ThreadPoolExecutor executor) {
            PoolRegistry.addWorker(executor, Thread.currentThread());
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.FieldValue("this$0") ThreadPoolExecutor executor) {
            PoolRegistry.removeWorker(executor, Thread.currentThread());
        }
    }
}
