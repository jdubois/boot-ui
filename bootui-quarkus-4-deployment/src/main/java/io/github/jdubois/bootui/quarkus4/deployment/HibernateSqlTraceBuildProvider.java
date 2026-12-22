package io.github.jdubois.bootui.quarkus4.deployment;

import io.github.jdubois.bootui.quarkus4.sqltrace.HibernateSqlTraceListener;
import io.quarkus.builder.BuildChainBuilder;
import io.quarkus.builder.BuildProvider;
import io.quarkus.builder.item.SimpleBuildItem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.builditem.LaunchModeBuildItem;
import io.quarkus.hibernate.orm.deployment.PersistenceUnitDescriptorBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.HibernateOrmIntegrationRuntimeConfiguredBuildItem;
import io.quarkus.hibernate.orm.runtime.migration.MultiTenancyStrategy;
import io.quarkus.runtime.LaunchMode;

/** Quarkus resolves even conditional @BuildStep signatures before it checks capabilities. */
public final class HibernateSqlTraceBuildProvider implements BuildProvider {
    static final class JdbcCapture extends SimpleBuildItem {}

    @Override
    public void installInto(BuildChainBuilder builder) {
        if (getClass()
                        .getClassLoader()
                        .getResource("io/quarkus/hibernate/orm/deployment/PersistenceUnitDescriptorBuildItem.class")
                != null) {
            Orm.install(builder);
        }
    }

    private static final class Orm {
        static void install(BuildChainBuilder builder) {
            builder.addBuildStep(context -> {
                        Capabilities capabilities = context.consume(Capabilities.class);
                        if (context.consume(LaunchModeBuildItem.class).getLaunchMode() == LaunchMode.NORMAL
                                || !capabilities.isPresent(Capability.HIBERNATE_ORM)
                                || !capabilities.isPresent(Capability.AGROAL)) return;
                        for (var unit : context.consumeMulti(PersistenceUnitDescriptorBuildItem.class)) {
                            if (!"<default>".equals(unit.getPersistenceUnitName())
                                    || unit.isReactive()
                                    || unit.isFromPersistenceXml()) continue;
                            var config = unit.getConfig();
                            if (config.getDataSource()
                                            .filter("<default>"::equals)
                                            .isEmpty()
                                    || config.getMultiTenancyStrategy() != MultiTenancyStrategy.NONE
                                    || config.getQuarkusConfigUnsupportedProperties().keySet().stream()
                                            .anyMatch(HibernateSqlTraceListener::customConnection)) continue;
                            context.produce(HibernateOrmIntegrationRuntimeConfiguredBuildItem.builder(
                                            "BootUI SQL Trace", unit.getPersistenceUnitName())
                                    .initListener(new HibernateSqlTraceListener())
                                    .build());
                            context.produce(new JdbcCapture());
                            break;
                        }
                    })
                    .consumes(Capabilities.class)
                    .consumes(LaunchModeBuildItem.class)
                    .consumes(PersistenceUnitDescriptorBuildItem.class)
                    .produces(HibernateOrmIntegrationRuntimeConfiguredBuildItem.class)
                    .produces(JdbcCapture.class)
                    .build();
        }
    }
}
