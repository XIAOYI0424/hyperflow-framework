package io.github.xiaoyi0424.hyperflow.adapters.tenant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TenantIsolationRouterTest {

    @Test
    void databaseModeRoutesToDedicatedDataSource() {
        TenantIsolationRouter router = new TenantIsolationRouter(TenantIsolationRouter.Mode.DATABASE);
        router.bind("t1", "ds_t1");
        assertEquals("ds_t1", router.dataSourceKey("t1"));
        assertEquals("default_t2", router.dataSourceKey("t2"));
        assertEquals("t_order", router.qualifiedTable("t1", "t_order"));
    }

    @Test
    void schemaModeQualifiesTable() {
        TenantIsolationRouter router = new TenantIsolationRouter(TenantIsolationRouter.Mode.SCHEMA);
        router.bind("t1", "schema_t1");
        assertEquals("schema_t1.t_order", router.qualifiedTable("t1", "t_order"));
    }

    @Test
    void sharedTableModeUsesSharedDataSource() {
        TenantIsolationRouter router = new TenantIsolationRouter(TenantIsolationRouter.Mode.SHARED_TABLE);
        assertEquals("shared", router.dataSourceKey("t1"));
        assertEquals("t_order", router.qualifiedTable("t1", "t_order"));
    }
}
