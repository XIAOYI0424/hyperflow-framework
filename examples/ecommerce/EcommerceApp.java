import io.github.xiaoyi0424.hyperflow.adapters.auth.FileUserDirectory;
import io.github.xiaoyi0424.hyperflow.adapters.business.BusinessGateway;
import io.github.xiaoyi0424.hyperflow.adapters.http.HyperFlowApplication;
import io.github.xiaoyi0424.hyperflow.adapters.store.FileRecordStore;
import io.github.xiaoyi0424.hyperflow.control.json.JsonCodec;
import io.github.xiaoyi0424.hyperflow.domain.command.JsonCommand;
import io.github.xiaoyi0424.hyperflow.domain.context.BizContext;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordOperation;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQuery;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordQueryResult;
import io.github.xiaoyi0424.hyperflow.spi.data.RecordStorePort;
import io.github.xiaoyi0424.hyperflow.spi.data.SequencerPort;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 网络电商系统示例（HyperFlow 框架）：仅「模型声明 models.json + 纯业务动作 ShopService」，
 * 零框架注解、零基础设施依赖。金额统一以「分（LONG）」表示，规避浮点与 JSON 精度问题。
 *
 * <p>演示的通用框架能力：声明式规则/唯一约束/敏感字段/一对多关系/行级数据权限、
 * BusinessGateway 受治理条件查询与规则复用、SequencerPort 持久化序列、
 * RecordStorePort.batch 批量原子结算、CAS 乐观锁库存扣减与并发补偿、
 * FileUserDirectory 动态身份（PBKDF2 登录 + 角色权限）、结构化错误响应。
 *
 * <pre>
 *   javac --release 21 -cp dist/hyperflow-demo.jar -d examples/ecommerce/classes examples/ecommerce/EcommerceApp.java
 *   java -cp "dist/hyperflow-demo.jar;examples/ecommerce/classes" EcommerceApp 8080 examples/ecommerce/models.json examples/ecommerce data/ecommerce examples/ecommerce/users.json
 * </pre>
 */
public final class EcommerceApp {

    private EcommerceApp() {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path modelFile = args.length > 1 ? Path.of(args[1]) : defaultPath("models.json", "examples/ecommerce/models.json");
        Path uiDir = args.length > 2 ? Path.of(args[2]) : defaultPath("index.html", "examples/ecommerce");
        Path dataDir = args.length > 3 ? Path.of(args[3]) : Path.of("data/ecommerce");
        Path usersFile = args.length > 4 ? Path.of(args[4]) : defaultPath("users.json", "examples/ecommerce/users.json");

        RecordStorePort store = new io.github.xiaoyi0424.hyperflow.adapters.store.InstrumentedRecordStore(
                new FileRecordStore(dataDir));
        FileUserDirectory users = FileUserDirectory.load(usersFile);
        ShopService shop = new ShopService(store);

        HyperFlowApplication.Running app = HyperFlowApplication.builder()
                .withModelConfig(modelFile)
                .withStore(store)
                .withTokenVerifier(users)
                .withAction("shop.seedDemo", shop::seedDemo)
                .withAction("product.list", shop::listProducts)
                .withAction("product.detail", shop::productDetail)
                .withAction("product.create", shop::createProduct)
                .withAction("product.update", shop::updateProduct)
                .withAction("product.delete", shop::deleteProduct)
                .withAction("product.import", shop::importProducts)
                .withAction("product.stats", shop::productStats)
                .withAction("cart.add", shop::cartAdd)
                .withAction("cart.update", shop::cartUpdate)
                .withAction("cart.remove", shop::cartRemove)
                .withAction("cart.list", shop::cartList)
                .withAction("cart.clear", shop::cartClear)
                .withAction("order.create", shop::createOrder)
                .withAction("order.pay", shop::payOrder)
                .withAction("order.cancel", shop::cancelOrder)
                .withAction("order.ship", shop::shipOrder)
                .withAction("order.complete", shop::completeOrder)
                .withAction("order.detail", shop::orderDetail)
                .withAction("order.myOrders", shop::myOrders)
                .withAction("order.stats", shop::orderStats)
                .withAction("order.closeExpired", shop::closeExpiredOrders)
                .withAction("review.create", shop::reviewCreate)
                .withAction("review.list", shop::reviewList)
                .withAction("review.stats", shop::reviewStats)
                .withAction("coupon.create", shop::couponCreate)
                .withAction("coupon.list", shop::couponList)
                .withAction("coupon.redeem", shop::couponRedeem)
                .withAction("address.add", shop::addressAdd)
                .withAction("address.list", shop::addressList)
                .withAction("address.setDefault", shop::addressSetDefault)
                .withAction("address.remove", shop::addressRemove)
                .withAction("refund.apply", shop::refundApply)
                .withAction("refund.list", shop::refundList)
                .withAction("refund.decide", shop::refundDecide)
                .withStaticSite("/shop/", uiDir)
                .start(port);

        shop.bind(app.gateway(), app.sequencer());
        System.out.println("HyperFlow Ecommerce listening: http://127.0.0.1:" + app.port() + "/shop/");
        System.out.println("  Models: " + modelFile.toAbsolutePath());
        System.out.println("  Users:  " + usersFile.toAbsolutePath());
        System.out.println("  Data:   " + dataDir.toAbsolutePath());
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        Thread.currentThread().join();
    }

    private static Path defaultPath(String localName, String repoRelative) {
        Path local = Path.of(localName);
        return Files.isRegularFile(local) ? local : Path.of(repoRelative);
    }

    /** 纯业务服务：只依赖 Domain / SPI，可直接 new 做单元测试。 */
    public static final class ShopService {
        static final String P = "t_product";
        static final String C = "t_cart_item";
        static final String O = "t_order";
        static final String I = "t_order_item";
        static final String R = "t_review";
        static final String PN = "t_coupon";
        static final String A = "t_address";
        static final String RF = "t_refund";
        static final Set<String> CATEGORIES = Set.of("DIGITAL", "BOOK", "HOME", "CLOTHING", "FOOD");

        private final RecordStorePort store;
        private final AtomicLong productSeq;
        private final AtomicLong cartSeq;
        private final AtomicLong orderSeq;
        private final AtomicLong orderItemSeq;
        private final AtomicLong reviewSeq;
        private final AtomicLong couponSeq;
        private final AtomicLong addressSeq;
        private final AtomicLong refundSeq;
        private volatile BusinessGateway gateway;
        private volatile SequencerPort sequencer;

        public ShopService(RecordStorePort store) {
            this.store = Objects.requireNonNull(store, "store");
            this.productSeq = new AtomicLong(maxId(store, P));
            this.cartSeq = new AtomicLong(maxId(store, C));
            this.orderSeq = new AtomicLong(maxId(store, O));
            this.orderItemSeq = new AtomicLong(maxId(store, I));
            this.reviewSeq = new AtomicLong(maxId(store, R));
            this.couponSeq = new AtomicLong(maxId(store, PN));
            this.addressSeq = new AtomicLong(maxId(store, A));
            this.refundSeq = new AtomicLong(maxId(store, RF));
        }

        public void bind(BusinessGateway gateway, SequencerPort sequencer) {
            this.gateway = gateway;
            this.sequencer = sequencer;
            advanceSequence(sequencer, "ec.product", maxId(store, P));
            advanceSequence(sequencer, "ec.cart", maxId(store, C));
            advanceSequence(sequencer, "ec.order", maxId(store, O));
            advanceSequence(sequencer, "ec.orderItem", maxId(store, I));
            advanceSequence(sequencer, "ec.review", maxId(store, R));
            advanceSequence(sequencer, "ec.coupon", maxId(store, PN));
            advanceSequence(sequencer, "ec.address", maxId(store, A));
            advanceSequence(sequencer, "ec.refund", maxId(store, RF));
        }

        private static void advanceSequence(SequencerPort seq, String name, long maxExistingId) {
            while (seq.current(name) < maxExistingId) {
                seq.next(name);
            }
        }

        private long nextId(String sequenceName) {
            SequencerPort seq = sequencer;
            if (seq != null) {
                return seq.next(sequenceName);
            }
            return switch (sequenceName) {
                case "ec.product" -> productSeq.incrementAndGet();
                case "ec.cart" -> cartSeq.incrementAndGet();
                case "ec.order" -> orderSeq.incrementAndGet();
                case "ec.orderItem" -> orderItemSeq.incrementAndGet();
                case "ec.review" -> reviewSeq.incrementAndGet();
                case "ec.coupon" -> couponSeq.incrementAndGet();
                case "ec.address" -> addressSeq.incrementAndGet();
                case "ec.refund" -> refundSeq.incrementAndGet();
                default -> throw new IllegalArgumentException("Unknown sequence: " + sequenceName);
            };
        }

        // ---------------------------------------------------------------- 商品目录

        public Map<String, Object> seedDemo(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            if (!listTenant(P, ctx).isEmpty()) {
                return Map.of("seeded", 0, "message", "商品已存在，跳过示例种子");
            }
            List<Map<String, Object>> seeds = List.of(
                    product("SKU-1001", "无线降噪耳机 Pro", "DIGITAL", 59900L, 29900L, 30, "主动降噪，续航 40 小时"),
                    product("SKU-1002", "机械键盘 87 键", "DIGITAL", 32900L, 15000L, 45, "热插拔轴体，三模连接"),
                    product("SKU-1003", "Type-C 扩展坞 7 合 1", "DIGITAL", 15900L, 6800L, 80, "4K HDMI + PD 100W"),
                    product("SKU-2001", "深入理解计算机系统", "BOOK", 13900L, 7200L, 60, "CSAPP 原书第 3 版"),
                    product("SKU-2002", "设计数据密集型应用", "BOOK", 11800L, 5900L, 8, "分布式系统经典"),
                    product("SKU-3001", "人体工学办公椅", "HOME", 89900L, 42000L, 12, "腰托可调，静音滚轮"),
                    product("SKU-3002", "LED 护眼台灯", "HOME", 19900L, 8200L, 50, "无频闪，色温可调"),
                    product("SKU-4001", "纯棉基础圆领 T 恤", "CLOTHING", 7900L, 2800L, 100, "260g 精梳棉，多色可选"),
                    product("SKU-5001", "挂耳精品咖啡礼盒", "FOOD", 8900L, 4100L, 70, "12 包单品产地风味"),
                    product("SKU-5002", "低糖坚果能量棒", "FOOD", 4900L, 1900L, 120, "每袋 10 支，便携补给"));
            List<RecordOperation> ops = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (Map<String, Object> seed : seeds) {
                Map<String, Object> record = normalizeProduct(seed, null, ctx);
                record.put("id", nextId("ec.product"));
                record.put("created_at", now);
                requireDeclaredRules("Product", record);
                ops.add(RecordOperation.insert(P, String.valueOf(record.get("id")), record));
            }
            applyBatch(ops);
            return Map.of("seeded", ops.size(), "message", "已写入 " + ops.size() + " 件示例商品");
        }

        public Map<String, Object> listProducts(JsonCommand cmd, BizContext ctx) {
            String category = cmd.string("category");
            String keyword = cmd.string("keyword");
            String status = cmd.string("status");
            String sort = cmd.string("sort");
            List<Map<String, Object>> all = new ArrayList<>(listTenant(P, ctx));
            if (category != null && !category.isBlank()) {
                all.removeIf(r -> !category.equals(r.get("category")));
            }
            if (status != null && !status.isBlank()) {
                all.removeIf(r -> !status.equals(r.get("status")));
            } else if (!isAdmin(ctx)) {
                all.removeIf(r -> !"ACTIVE".equals(r.get("status")));
            }
            if (keyword != null && !keyword.isBlank()) {
                String kw = keyword.toLowerCase(Locale.ROOT);
                all.removeIf(r -> !String.valueOf(r.get("name")).toLowerCase(Locale.ROOT).contains(kw)
                        && !String.valueOf(r.get("sku")).toLowerCase(Locale.ROOT).contains(kw));
            }
            Comparator<Map<String, Object>> comparator;
            if ("price_asc".equals(sort)) {
                comparator = Comparator.comparingLong(r -> asLong(r.get("price_cents")));
            } else if ("price_desc".equals(sort)) {
                comparator = Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("price_cents"))).reversed();
            } else {
                comparator = Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("id"))).reversed();
            }
            all.sort(comparator.thenComparingLong(r -> asLong(r.get("id"))));
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : all) {
                out.add(productView(r, ctx));
            }
            return Map.of("products", out, "total", out.size());
        }

        public Map<String, Object> productDetail(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            return productView(requireOwned(P, id, ctx), ctx);
        }

        public Map<String, Object> createProduct(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            Map<String, Object> record = normalizeProduct(cmd.body(), null, ctx);
            assertSkuUnique(String.valueOf(record.get("sku")), 0L, ctx);
            long id = nextId("ec.product");
            record.put("id", id);
            record.put("created_at", System.currentTimeMillis());
            requireDeclaredRules("Product", record);
            store.insert(P, String.valueOf(id), record);
            return productView(record, ctx);
        }

        public Map<String, Object> updateProduct(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            long id = cmd.requiredLong("id");
            Map<String, Object> existing = requireOwned(P, id, ctx);
            Map<String, Object> merged = new LinkedHashMap<>(existing);
            merged.putAll(cmd.body());
            Map<String, Object> record = normalizeProduct(merged, existing, ctx);
            assertSkuUnique(String.valueOf(record.get("sku")), id, ctx);
            record.put("id", id);
            record.put("created_at", existing.get("created_at"));
            requireDeclaredRules("Product", record);
            store.update(P, String.valueOf(id), record);
            return productView(record, ctx);
        }

        public Map<String, Object> deleteProduct(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            long id = cmd.requiredLong("id");
            requireOwned(P, id, ctx);
            for (Map<String, Object> item : listTenant(C, ctx)) {
                if (asLong(item.get("product_id")) == id) {
                    throw new IllegalArgumentException("商品仍在购物车中，无法删除: " + id);
                }
            }
            for (Map<String, Object> item : listTenant(I, ctx)) {
                if (asLong(item.get("product_id")) == id) {
                    throw new IllegalArgumentException("商品已有订单明细，无法删除（请改为下架）: " + id);
                }
            }
            store.delete(P, String.valueOf(id));
            return Map.of("deleted", true, "id", id);
        }

        public Map<String, Object> importProducts(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            Object raw = cmd.body().get("products");
            if (!(raw instanceof List<?> items) || items.isEmpty()) {
                throw new IllegalArgumentException("products 必须是非空数组");
            }
            List<Map<String, Object>> records = new ArrayList<>();
            Set<String> batchSkus = new java.util.HashSet<>();
            for (int i = 0; i < items.size(); i++) {
                if (!(items.get(i) instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 个商品格式非法");
                }
                Map<String, Object> input = new LinkedHashMap<>();
                map.forEach((k, v) -> input.put(String.valueOf(k), v));
                try {
                    Map<String, Object> record = normalizeProduct(input, null, ctx);
                    String sku = String.valueOf(record.get("sku"));
                    if (!batchSkus.add(sku)) {
                        throw new IllegalArgumentException("批次内 SKU 重复: " + sku);
                    }
                    assertSkuUnique(sku, 0L, ctx);
                    record.put("id", nextId("ec.product"));
                    record.put("created_at", System.currentTimeMillis());
                    requireDeclaredRules("Product", record);
                    records.add(record);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 个商品校验失败: " + e.getMessage());
                }
            }
            List<RecordOperation> ops = new ArrayList<>();
            for (Map<String, Object> record : records) {
                ops.add(RecordOperation.insert(P, String.valueOf(record.get("id")), record));
            }
            applyBatch(ops); // 批量原子写：任一失败整体回滚，不留半截商品
            return Map.of("imported", ops.size(), "ids", records.stream().map(r -> r.get("id")).toList());
        }

        public Map<String, Object> productStats(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            List<Map<String, Object>> all = listTenant(P, ctx);
            long active = 0;
            long totalStock = 0;
            long inventoryValueCents = 0;
            Map<String, Long> byCategory = new LinkedHashMap<>();
            List<Map<String, Object>> lowStock = new ArrayList<>();
            for (Map<String, Object> p : all) {
                long stock = asLong(p.get("stock"));
                long price = asLong(p.get("price_cents"));
                totalStock += stock;
                inventoryValueCents += stock * price;
                if ("ACTIVE".equals(p.get("status"))) {
                    active++;
                }
                byCategory.merge(String.valueOf(p.get("category")), 1L, Long::sum);
                if (stock < 10) {
                    lowStock.add(productView(p, ctx));
                }
            }
            lowStock.sort(Comparator.comparingLong(r -> asLong(r.get("stock"))));
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("productCount", all.size());
            summary.put("activeCount", active);
            summary.put("totalStock", totalStock);
            summary.put("inventoryValueCents", inventoryValueCents);
            summary.put("lowStockCount", lowStock.size());
            return Map.of("summary", summary, "byCategory", byCategory, "lowStock", lowStock);
        }

        // ---------------------------------------------------------------- 购物车

        public Map<String, Object> cartAdd(JsonCommand cmd, BizContext ctx) {
            long productId = cmd.requiredLong("productId");
            long quantity = cmd.requiredLong("quantity");
            requireQuantity(quantity);
            Map<String, Object> product = requireOwned(P, productId, ctx);
            requireActive(product);
            if (quantity > asLong(product.get("stock"))) {
                throw new IllegalArgumentException("库存不足：可选 " + product.get("stock"));
            }
            Map<String, Object> existing = findCartItem(productId, ctx);
            if (existing != null) {
                long merged = asLong(existing.get("quantity")) + quantity;
                if (merged > 99 || merged > asLong(product.get("stock"))) {
                    throw new IllegalArgumentException("购物车数量超出上限或库存");
                }
                existing.put("quantity", merged);
                store.update(C, String.valueOf(existing.get("id")), existing);
                return cartItemView(existing, product);
            }
            long id = nextId("ec.cart");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("tenant_id", ctx.tenantId());
            item.put("user_id", ctx.userId());
            item.put("product_id", productId);
            item.put("quantity", quantity);
            item.put("created_at", System.currentTimeMillis());
            store.insert(C, String.valueOf(id), item);
            return cartItemView(item, product);
        }

        public Map<String, Object> cartUpdate(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            long quantity = cmd.requiredLong("quantity");
            requireQuantity(quantity);
            Map<String, Object> item = requireOwned(C, id, ctx);
            requireSelf(item, ctx, "无权修改他人购物车");
            Map<String, Object> product = requireOwned(P, asLong(item.get("product_id")), ctx);
            requireActive(product);
            if (quantity > asLong(product.get("stock"))) {
                throw new IllegalArgumentException("库存不足：可选 " + product.get("stock"));
            }
            item.put("quantity", quantity);
            store.update(C, String.valueOf(id), item);
            return cartItemView(item, product);
        }

        public Map<String, Object> cartRemove(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            Map<String, Object> item = requireOwned(C, id, ctx);
            requireSelf(item, ctx, "无权删除他人购物车项");
            store.delete(C, String.valueOf(id));
            return Map.of("removed", true, "id", id);
        }

        public Map<String, Object> cartList(JsonCommand cmd, BizContext ctx) {
            BusinessGateway gw = gateway;
            List<Map<String, Object>> items = new ArrayList<>();
            if (gw != null) {
                // 购物车是用户域数据：走受治理网关（权限过滤先行 + 过滤/排序下推）
                RecordQueryResult result = gw.query("CartItem", RecordQuery.none()
                        .withFilter("user_id", ctx.userId())
                        .withOrder(RecordQuery.Order.desc("created_at")), ctx);
                items.addAll(result.items());
            } else {
                items.addAll(listTenant(C, ctx));
                items.removeIf(r -> !Objects.equals(String.valueOf(r.get("user_id")), ctx.userId()));
                items.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("created_at"))).reversed());
            }
            List<Map<String, Object>> out = new ArrayList<>();
            long totalCents = 0;
            long totalQuantity = 0;
            for (Map<String, Object> item : items) {
                Map<String, Object> product = store.findById(P, String.valueOf(item.get("product_id"))).orElse(null);
                if (product == null) {
                    continue;
                }
                long qty = asLong(item.get("quantity"));
                long price = asLong(product.get("price_cents"));
                totalCents += qty * price;
                totalQuantity += qty;
                out.add(cartItemView(item, product));
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("items", out);
            result.put("totalCents", totalCents);
            result.put("totalQuantity", totalQuantity);
            return result;
        }

        public Map<String, Object> cartClear(JsonCommand cmd, BizContext ctx) {
            List<Map<String, Object>> items = userCartItems(ctx);
            List<RecordOperation> ops = new ArrayList<>();
            for (Map<String, Object> item : items) {
                ops.add(RecordOperation.delete(C, String.valueOf(item.get("id"))));
            }
            applyBatch(ops);
            return Map.of("cleared", ops.size());
        }

        // ---------------------------------------------------------------- 订单

        public Map<String, Object> createOrder(JsonCommand cmd, BizContext ctx) {
            String address = cmd.string("address");
            long addressId = asLong(cmd.body().get("addressId"));
            if ((address == null || address.isBlank()) && addressId > 0) {
                Map<String, Object> addr = requireOwned(A, addressId, ctx);
                address = String.valueOf(addr.get("detail"));
            }
            if (address == null || address.isBlank()) {
                Map<String, Object> def = defaultAddress(ctx);
                address = def != null ? String.valueOf(def.get("detail")) : "演示收货地址（默认）";
            }
            if (address.length() < 2 || address.length() > 200) {
                throw new IllegalArgumentException("收货地址长度必须在 2~200 之间");
            }
            List<Map<String, Object>> cart = userCartItems(ctx);
            if (cart.isEmpty()) {
                throw new IllegalArgumentException("购物车为空，无法结算");
            }
            // 优惠券：核销门槛与抵扣额（管理员发放，买家按券码使用）
            String couponCode = cmd.string("couponCode");
            Map<String, Object> coupon = null;
            long discountCents = 0L;
            if (couponCode != null && !couponCode.isBlank()) {
                coupon = activeCoupon(couponCode, ctx);
                if (coupon == null) {
                    throw new IllegalArgumentException("优惠券不存在或已停用: " + couponCode);
                }
            }
            long orderId = nextId("ec.order");
            long now = System.currentTimeMillis();
            Map<String, Object> order = new LinkedHashMap<>();
            order.put("id", orderId);
            order.put("tenant_id", ctx.tenantId());
            order.put("user_id", ctx.userId());
            order.put("order_no", "EC-" + orderId + "-" + (now % 100000));
            order.put("status", "CREATED");
            order.put("product_count", 0L);
            order.put("total_cents", 0L);
            order.put("address", address);
            order.put("created_at", now);
            order.put("paid_at", 0L);
            order.put("closed_at", 0L);

            List<RecordOperation> ops = new ArrayList<>();
            List<Map<String, Object>> itemViews = new ArrayList<>();
            List<long[]> deductions = new ArrayList<>();
            long totalCents = 0;
            long count = 0;
            try {
                for (Map<String, Object> ci : cart) {
                    long productId = asLong(ci.get("product_id"));
                    long quantity = asLong(ci.get("quantity"));
                    Map<String, Object> locked = deductStock(productId, quantity, ctx);
                    deductions.add(new long[]{productId, quantity}); // 批量失败时按实际扣减量补偿
                    long price = asLong(locked.get("price_cents"));
                    long subtotal = price * quantity;
                    totalCents += subtotal;
                    count += quantity;

                    long itemId = nextId("ec.orderItem");
                    Map<String, Object> oi = new LinkedHashMap<>();
                    oi.put("id", itemId);
                    oi.put("tenant_id", ctx.tenantId());
                    oi.put("user_id", ctx.userId());
                    oi.put("order_id", orderId);
                    oi.put("product_id", productId);
                    oi.put("product_name", locked.get("name"));
                    oi.put("quantity", quantity);
                    oi.put("unit_price_cents", price);
                    oi.put("subtotal_cents", subtotal);
                    requireDeclaredRules("OrderItem", withIdAndTenant(oi, itemId, ctx));
                    ops.add(RecordOperation.insert(I, String.valueOf(itemId), oi));
                    itemViews.add(orderItemView(oi));
                    ops.add(RecordOperation.delete(C, String.valueOf(ci.get("id"))));
                }
                if (coupon != null) {
                    if (totalCents < asLong(coupon.get("min_spend_cents"))) {
                        throw new IllegalArgumentException("订单未达优惠券满减门槛: "
                                + coupon.get("min_spend_cents") + " 分");
                    }
                    discountCents = Math.min(asLong(coupon.get("discount_cents")), totalCents - 1);
                }
                order.put("product_count", count);
                order.put("total_cents", totalCents - discountCents);
                order.put("coupon_code", coupon == null ? "" : String.valueOf(coupon.get("code")));
                order.put("discount_cents", discountCents);
                requireDeclaredRules("Order", order);
                ops.add(0, RecordOperation.insert(O, String.valueOf(orderId), order));
                applyBatch(ops); // 订单 + 明细 + 清空购物车 原子提交
            } catch (RuntimeException failure) {
                // 补偿事务：批量提交失败时按当前版本 CAS 恢复已扣减的库存
                for (long[] deduction : deductions) {
                    restoreStock(deduction[0], deduction[1], ctx);
                }
                throw failure;
            }
            // 订单提交成功后核销优惠券（单次使用；不纳入库存补偿范围）
            if (coupon != null) {
                coupon.put("status", "DISABLED");
                casStore(PN, asLong(coupon.get("id")), coupon, ctx, 3);
            }
            Map<String, Object> view = new LinkedHashMap<>(orderView(order));
            view.put("items", itemViews);
            return view;
        }

        public Map<String, Object> payOrder(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            Map<String, Object> order = requireOwnedOrder(id, ctx);
            if (!"CREATED".equals(order.get("status"))) {
                throw new IllegalArgumentException("仅待支付订单可支付，当前状态: " + order.get("status"));
            }
            order.put("status", "PAID");
            order.put("paid_at", System.currentTimeMillis());
            casStore(O, id, order, ctx, 3);
            return orderView(order);
        }

        public Map<String, Object> cancelOrder(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            Map<String, Object> order = requireOwnedOrder(id, ctx);
            String status = String.valueOf(order.get("status"));
            if (!"CREATED".equals(status) && !"PAID".equals(status)) {
                throw new IllegalArgumentException("当前状态不可取消: " + status);
            }
            order.put("status", "CANCELLED");
            order.put("closed_at", System.currentTimeMillis());
            casStore(O, id, order, ctx, 3);
            for (Map<String, Object> item : itemsOfOrder(id, ctx)) {
                Map<String, Object> product = store.findById(P, String.valueOf(item.get("product_id"))).orElse(null);
                if (product != null) {
                    long qty = asLong(item.get("quantity"));
                    product.put("stock", asLong(product.get("stock")) + qty);
                    casStore(P, asLong(product.get("id")), product, ctx, 3);
                }
            }
            return orderView(order);
        }

        public Map<String, Object> shipOrder(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            long id = cmd.requiredLong("id");
            Map<String, Object> order = requireOwned(O, id, ctx);
            if (!"PAID".equals(order.get("status"))) {
                throw new IllegalArgumentException("仅 PAID 订单可执行此操作，当前状态: " + order.get("status"));
            }
            String trackingNo = cmd.string("trackingNo");
            if (trackingNo == null || trackingNo.isBlank()) {
                trackingNo = "TRK-" + id + "-" + (System.currentTimeMillis() % 100000);
            }
            if (trackingNo.length() < 4 || trackingNo.length() > 40) {
                throw new IllegalArgumentException("物流单号长度必须在 4~40 之间");
            }
            order.put("status", "SHIPPED");
            order.put("tracking_no", trackingNo);
            casStore(O, id, order, ctx, 3);
            return orderView(order);
        }

        /** 生产化：管理员批量关闭超时未支付订单并释放库存（默认 30 分钟，可传 maxAgeSeconds 覆盖）。 */
        public Map<String, Object> closeExpiredOrders(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            long maxAgeSeconds = cmd.body().get("maxAgeSeconds") == null
                    ? 1800L : asLong(cmd.body().get("maxAgeSeconds"));
            long now = System.currentTimeMillis();
            List<Long> closed = new ArrayList<>();
            for (Map<String, Object> order : listTenant(O, ctx)) {
                if (!"CREATED".equals(order.get("status"))) {
                    continue;
                }
                long createdAt = asLong(order.get("created_at"));
                if (now - createdAt < maxAgeSeconds * 1000L) {
                    continue;
                }
                long id = asLong(order.get("id"));
                Map<String, Object> updated = new LinkedHashMap<>(order);
                updated.put("status", "CANCELLED");
                updated.put("closed_at", now);
                casStore(O, id, updated, ctx, 3);
                for (Map<String, Object> item : itemsOfOrder(id, ctx)) {
                    restoreStock(asLong(item.get("product_id")), asLong(item.get("quantity")), ctx);
                }
                closed.add(id);
            }
            return Map.of("closed", closed.size(), "orderIds", closed);
        }

        public Map<String, Object> completeOrder(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            return transitionOrder(cmd.requiredLong("id"), "SHIPPED", "COMPLETED", ctx);
        }

        public Map<String, Object> orderDetail(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            Map<String, Object> order = requireOwnedOrder(id, ctx);
            Map<String, Object> view = new LinkedHashMap<>(orderView(order));
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map<String, Object> item : itemsOfOrder(id, ctx)) {
                items.add(orderItemView(item));
            }
            view.put("items", items);
            return view;
        }

        public Map<String, Object> myOrders(JsonCommand cmd, BizContext ctx) {
            String status = cmd.string("status");
            int pageNo = (int) asLong(cmd.body().get("pageNo"));
            int pageSize = (int) asLong(cmd.body().get("pageSize"));
            BusinessGateway gw = gateway;
            List<Map<String, Object>> orders = new ArrayList<>();
            long total;
            if (gw != null) {
                RecordQuery query = RecordQuery.none()
                        .withFilter("user_id", ctx.userId())
                        .withOrder(RecordQuery.Order.desc("created_at"));
                if (status != null && !status.isBlank()) {
                    query = query.withFilter("status", status);
                }
                if (pageNo > 0 && pageSize > 0) {
                    query = query.page(pageNo, pageSize);
                }
                RecordQueryResult result = gw.query("Order", query, ctx);
                orders.addAll(result.items());
                total = result.total();
            } else {
                for (Map<String, Object> r : listTenant(O, ctx)) {
                    if (Objects.equals(String.valueOf(r.get("user_id")), ctx.userId())
                            && (status == null || status.isBlank() || status.equals(r.get("status")))) {
                        orders.add(r);
                    }
                }
                orders.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("created_at"))).reversed());
                total = orders.size();
                if (pageNo > 0 && pageSize > 0) {
                    int from = Math.min((pageNo - 1) * pageSize, orders.size());
                    int to = Math.min(from + pageSize, orders.size());
                    orders = new ArrayList<>(orders.subList(from, to));
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> order : orders) {
                out.add(orderView(order));
            }
            return Map.of("orders", out, "total", total);
        }

        public Map<String, Object> orderStats(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            List<Map<String, Object>> orders = listTenant(O, ctx);
            Map<String, Long> byStatus = new LinkedHashMap<>();
            long revenueCents = 0;
            long soldUnits = 0;
            for (Map<String, Object> order : orders) {
                String status = String.valueOf(order.get("status"));
                byStatus.merge(status, 1L, Long::sum);
                if ("PAID".equals(status) || "SHIPPED".equals(status) || "COMPLETED".equals(status)) {
                    revenueCents += asLong(order.get("total_cents"));
                }
            }
            Map<Long, long[]> productSales = new LinkedHashMap<>();
            for (Map<String, Object> item : listTenant(I, ctx)) {
                long pid = asLong(item.get("product_id"));
                long[] pair = productSales.computeIfAbsent(pid, k -> new long[2]);
                pair[0] += asLong(item.get("quantity"));
                pair[1] += asLong(item.get("subtotal_cents"));
            }
            List<Map<String, Object>> topProducts = new ArrayList<>();
            for (Map.Entry<Long, long[]> e : productSales.entrySet()) {
                long pid = e.getKey();
                long[] pair = e.getValue();
                soldUnits += pair[0];
                Map<String, Object> p = store.findById(P, String.valueOf(pid)).orElse(Map.of());
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("productId", pid);
                row.put("name", p.getOrDefault("name", "已删除商品"));
                row.put("soldUnits", pair[0]);
                row.put("salesCents", pair[1]);
                topProducts.add(row);
            }
            topProducts.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("soldUnits"))).reversed());

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("orderCount", orders.size());
            summary.put("revenueCents", revenueCents);
            summary.put("soldUnits", soldUnits);
            return Map.of("summary", summary, "byStatus", byStatus, "topProducts", topProducts);
        }

        // ---------------------------------------------------------------- 商品评价

        /** 评价：买家仅可评价「已完成」且属于自己的订单中的商品，每单每商品限评一次；展示评分统计。 */
        public Map<String, Object> reviewCreate(JsonCommand cmd, BizContext ctx) {
            long productId = cmd.requiredLong("productId");
            long orderId = cmd.requiredLong("orderId");
            long rating = cmd.requiredLong("rating");
            String comment = text(cmd.string("comment"), "评价内容");
            Map<String, Object> order = requireOwnedOrder(orderId, ctx);
            if (!"COMPLETED".equals(order.get("status"))) {
                throw new IllegalArgumentException("仅已完成订单可评价，当前状态: " + order.get("status"));
            }
            boolean bought = false;
            for (Map<String, Object> item : itemsOfOrder(orderId, ctx)) {
                if (asLong(item.get("product_id")) == productId) {
                    bought = true;
                    break;
                }
            }
            if (!bought) {
                throw new IllegalArgumentException("该商品不在订单 " + orderId + " 中");
            }
            for (Map<String, Object> existing : listTenant(R, ctx)) {
                if (asLong(existing.get("product_id")) == productId
                        && asLong(existing.get("order_id")) == orderId
                        && Objects.equals(String.valueOf(existing.get("user_id")), ctx.userId())) {
                    throw new IllegalArgumentException("该订单商品已评价");
                }
            }
            Map<String, Object> review = new LinkedHashMap<>();
            review.put("id", nextId("ec.review"));
            review.put("tenant_id", ctx.tenantId());
            review.put("user_id", ctx.userId());
            review.put("product_id", productId);
            review.put("order_id", orderId);
            review.put("rating", rating);
            review.put("comment", comment);
            review.put("created_at", System.currentTimeMillis());
            requireDeclaredRules("Review", review);
            store.insert(R, String.valueOf(review.get("id")), review);
            return Map.of("id", review.get("id"), "rating", rating, "productId", productId);
        }

        /** 商品评价列表：按 product_id 过滤（走二级索引下推），买家仅见本人评价，管理员见全部。 */
        public Map<String, Object> reviewList(JsonCommand cmd, BizContext ctx) {
            long productId = cmd.requiredLong("productId");
            BusinessGateway gw = gateway;
            List<Map<String, Object>> rows = new ArrayList<>();
            if (gw != null) {
                rows.addAll(gw.query("Review", RecordQuery.none()
                        .withFilter("product_id", productId)
                        .withOrder(RecordQuery.Order.desc("created_at")), ctx).items());
            } else {
                for (Map<String, Object> r : listTenant(R, ctx)) {
                    if (asLong(r.get("product_id")) == productId) {
                        rows.add(r);
                    }
                }
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("id", asLong(r.get("id")));
                v.put("userId", r.get("user_id"));
                v.put("productId", asLong(r.get("product_id")));
                v.put("rating", asLong(r.get("rating")));
                v.put("comment", r.get("comment"));
                v.put("createdAt", asLong(r.get("created_at")));
                out.add(v);
            }
            return Map.of("reviews", out, "total", out.size());
        }

        /** 商品评分统计：平均分、评分数与星级分布（管理员或公开视图）。 */
        public Map<String, Object> reviewStats(JsonCommand cmd, BizContext ctx) {
            long productId = cmd.requiredLong("productId");
            long count = 0;
            long sum = 0;
            Map<String, Long> distribution = new LinkedHashMap<>();
            for (Map<String, Object> r : listTenant(R, ctx)) {
                if (asLong(r.get("product_id")) == productId) {
                    long rating = asLong(r.get("rating"));
                    count++;
                    sum += rating;
                    distribution.merge(String.valueOf(rating) + "星", 1L, Long::sum);
                }
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("productId", productId);
            summary.put("reviewCount", count);
            summary.put("avgRating", count == 0 ? 0.0 : Math.round(sum * 10.0 / count) / 10.0);
            summary.put("distribution", distribution);
            return summary;
        }

        // ---------------------------------------------------------------- 优惠券

        /** 管理员发放优惠券：唯一券码 + 声明式规则 + 满减门槛。 */
        public Map<String, Object> couponCreate(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            String code = upper(cmd.string("code"));
            long discount = cmd.requiredLong("discount_cents");
            long minSpend = asLong(cmd.body().get("min_spend_cents"));
            for (Map<String, Object> c : listTenant(PN, ctx)) {
                if (code.equals(c.get("code"))) {
                    throw new IllegalArgumentException("券码已存在: " + code);
                }
            }
            Map<String, Object> coupon = new LinkedHashMap<>();
            coupon.put("id", nextId("ec.coupon"));
            coupon.put("tenant_id", ctx.tenantId());
            coupon.put("owner_user_id", ctx.userId());
            coupon.put("code", code);
            coupon.put("discount_cents", discount);
            coupon.put("min_spend_cents", minSpend);
            coupon.put("status", "ACTIVE");
            coupon.put("created_at", System.currentTimeMillis());
            requireDeclaredRules("Coupon", coupon);
            store.insert(PN, String.valueOf(coupon.get("id")), coupon);
            return couponView(coupon);
        }

        /** 券列表：管理员见全部；买家仅见在售券（可下单使用）。 */
        public Map<String, Object> couponList(JsonCommand cmd, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> c : listTenant(PN, ctx)) {
                if (isAdmin(ctx) || "ACTIVE".equals(c.get("status"))) {
                    out.add(couponView(c));
                }
            }
            return Map.of("coupons", out, "total", out.size());
        }

        /** 校验并核销券码（下单时内部调用；成功后将券置为 DISABLED，单次使用）。 */
        private Map<String, Object> activeCoupon(String code, BizContext ctx) {
            String target = code.trim().toUpperCase(Locale.ROOT);
            for (Map<String, Object> c : listTenant(PN, ctx)) {
                if (target.equals(c.get("code"))) {
                    return "ACTIVE".equals(c.get("status")) ? c : null;
                }
            }
            return null;
        }

        /** 手动核销券码（演示券的独立校验入口，便于框架能力测试）。 */
        public Map<String, Object> couponRedeem(JsonCommand cmd, BizContext ctx) {
            String code = upper(cmd.string("code"));
            Map<String, Object> coupon = activeCoupon(code, ctx);
            if (coupon == null) {
                throw new IllegalArgumentException("优惠券不存在或已停用: " + code);
            }
            long minSpend = asLong(coupon.get("min_spend_cents"));
            long spend = (cmd.body().get("orderCents") == null ? minSpend : asLong(cmd.body().get("orderCents")));
            if (spend < minSpend) {
                throw new IllegalArgumentException("未达满减门槛: " + minSpend + " 分");
            }
            coupon.put("status", "DISABLED");
            casStore(PN, asLong(coupon.get("id")), coupon, ctx, 3);
            return Map.of("code", code, "discountCents", asLong(coupon.get("discount_cents")), "redeemed", true);
        }

        // ---------------------------------------------------------------- 收货地址簿

        /** 新增收货地址：用户域行级隔离；首个地址或显式 is_default 自动成为默认地址。 */
        public Map<String, Object> addressAdd(JsonCommand cmd, BizContext ctx) {
            String receiver = text(cmd.string("receiver"), "收件人");
            String phone = text(cmd.string("phone"), "联系电话");
            String detail = text(cmd.string("detail"), "详细地址");
            boolean defaultFlag = cmd.booleanValue("isDefault", false);
            List<Map<String, Object>> existing = userAddresses(ctx);
            if (existing.isEmpty()) {
                defaultFlag = true;
            }
            Map<String, Object> address = new LinkedHashMap<>();
            address.put("id", nextId("ec.address"));
            address.put("tenant_id", ctx.tenantId());
            address.put("user_id", ctx.userId());
            address.put("receiver", receiver);
            address.put("phone", phone);
            address.put("detail", detail);
            address.put("is_default", defaultFlag);
            address.put("created_at", System.currentTimeMillis());
            requireDeclaredRules("Address", address);
            if (defaultFlag) {
                for (Map<String, Object> old : existing) {
                    old.put("is_default", false);
                    casStore(A, asLong(old.get("id")), old, ctx, 3);
                }
            }
            store.insert(A, String.valueOf(address.get("id")), address);
            return addressView(address, ctx);
        }

        /** 地址列表：买家仅见本人地址（敏感 phone 按列级权限隐藏），管理员见全部。 */
        public Map<String, Object> addressList(JsonCommand cmd, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> a : isAdmin(ctx) ? listTenant(A, ctx) : userAddresses(ctx)) {
                out.add(addressView(a, ctx));
            }
            return Map.of("addresses", out, "total", out.size());
        }

        /** 设置默认地址：先清旧默认再 CAS 设新默认。 */
        public Map<String, Object> addressSetDefault(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            requireOwned(A, id, ctx);
            for (Map<String, Object> old : userAddresses(ctx)) {
                boolean target = asLong(old.get("id")) == id;
                if ((Boolean) old.get("is_default") != target) {
                    old.put("is_default", target);
                    casStore(A, asLong(old.get("id")), old, ctx, 3);
                }
            }
            return addressView(requireOwned(A, id, ctx), ctx);
        }

        public Map<String, Object> addressRemove(JsonCommand cmd, BizContext ctx) {
            long id = cmd.requiredLong("id");
            requireOwned(A, id, ctx);
            store.delete(A, String.valueOf(id));
            return Map.of("deleted", true, "id", id);
        }

        // ---------------------------------------------------------------- 退款 / 售后

        /** 申请退款：仅 PAID / SHIPPED / COMPLETED 订单可申请，同一订单仅一笔待处理退款。 */
        public Map<String, Object> refundApply(JsonCommand cmd, BizContext ctx) {
            long orderId = cmd.requiredLong("orderId");
            String reason = text(cmd.string("reason"), "退款原因");
            Map<String, Object> order = requireOwnedOrder(orderId, ctx);
            String status = String.valueOf(order.get("status"));
            if (!Set.of("PAID", "SHIPPED", "COMPLETED").contains(status)) {
                throw new IllegalArgumentException("当前订单状态不可申请退款: " + status);
            }
            for (Map<String, Object> r : listTenant(RF, ctx)) {
                if (asLong(r.get("order_id")) == orderId && "PENDING".equals(r.get("status"))) {
                    throw new IllegalArgumentException("该订单已有待处理退款申请");
                }
            }
            Map<String, Object> refund = new LinkedHashMap<>();
            refund.put("id", nextId("ec.refund"));
            refund.put("tenant_id", ctx.tenantId());
            refund.put("user_id", ctx.userId());
            refund.put("order_id", orderId);
            refund.put("amount_cents", asLong(order.get("total_cents")));
            refund.put("reason", reason);
            refund.put("status", "PENDING");
            refund.put("created_at", System.currentTimeMillis());
            refund.put("closed_at", 0L);
            requireDeclaredRules("Refund", refund);
            store.insert(RF, String.valueOf(refund.get("id")), refund);
            return refundView(refund);
        }

        /** 退款列表：买家仅本人，管理员全部。 */
        public Map<String, Object> refundList(JsonCommand cmd, BizContext ctx) {
            String status = cmd.string("status");
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : isAdmin(ctx) ? listTenant(RF, ctx) : userRefunds(ctx)) {
                if (status == null || status.isBlank() || status.equals(r.get("status"))) {
                    out.add(refundView(r));
                }
            }
            return Map.of("refunds", out, "total", out.size());
        }

        /** 管理员审批退款：APPROVED 时订单状态置为 CANCELLED 并恢复库存（幂等防重）。 */
        public Map<String, Object> refundDecide(JsonCommand cmd, BizContext ctx) {
            requireAdmin(ctx);
            long id = cmd.requiredLong("id");
            String decision = upper(cmd.string("decision"));
            if (!Set.of("APPROVED", "REJECTED").contains(decision)) {
                throw new IllegalArgumentException("decision 必须为 APPROVED 或 REJECTED");
            }
            Map<String, Object> refund = requireOwned(RF, id, ctx);
            if (!"PENDING".equals(refund.get("status"))) {
                throw new IllegalArgumentException("退款申请已处理: " + refund.get("status"));
            }
            refund.put("status", decision);
            refund.put("closed_at", System.currentTimeMillis());
            casStore(RF, id, refund, ctx, 3);
            if ("APPROVED".equals(decision)) {
                long orderId = asLong(refund.get("order_id"));
                Map<String, Object> order = store.findById(O, String.valueOf(orderId)).orElse(null);
                if (order != null && !"CANCELLED".equals(order.get("status"))) {
                    order.put("status", "CANCELLED");
                    order.put("closed_at", System.currentTimeMillis());
                    casStore(O, orderId, order, ctx, 3);
                    for (Map<String, Object> item : itemsOfOrder(orderId, ctx)) {
                        Map<String, Object> product = store.findById(P, String.valueOf(item.get("product_id"))).orElse(null);
                        if (product != null) {
                            product.put("stock", asLong(product.get("stock")) + asLong(item.get("quantity")));
                            casStore(P, asLong(product.get("id")), product, ctx, 3);
                        }
                    }
                }
            }
            return refundView(refund);
        }

        // ---------------------------------------------------------------- 内部工具

        /**
         * CAS 扣库存：严格「先读版本、再读记录、最后 CAS」——expectedVersion 必须对应所读库存快照，
         * 否则并发时后提交者会用最新版本号基于过期库存写入（丢失扣减 / 超卖）。
         * 失败即重试，成功返回扣减前的商品快照（补偿时按当前版本再 CAS）。
         */
        private Map<String, Object> deductStock(long productId, long quantity, BizContext ctx) {
            String key = String.valueOf(productId);
            for (int retry = 0; retry < 8; retry++) {
                long expected = store.versionOf(P, key);
                Map<String, Object> product = store.findById(P, key)
                        .orElseThrow(() -> new IllegalArgumentException("商品不存在: " + productId));
                if (!Objects.equals(String.valueOf(product.get("tenant_id")), ctx.tenantId())) {
                    throw new IllegalArgumentException("商品不存在或无权访问: " + productId);
                }
                requireActive(product);
                long stock = asLong(product.get("stock"));
                if (stock < quantity) {
                    throw new IllegalArgumentException("库存不足：" + product.get("name")
                            + "（需 " + quantity + "，剩 " + stock + "）");
                }
                Map<String, Object> updated = new LinkedHashMap<>(product);
                updated.put("stock", stock - quantity);
                if (store.casUpdate(P, key, expected, updated)) {
                    return product;
                }
            }
            throw new IllegalStateException("库存并发扣减冲突，请重试: " + productId);
        }

        /** 补偿：同样遵循「先版本后记录」CAS 恢复批量提交失败时已扣减的库存。 */
        private void restoreStock(long productId, long quantity, BizContext ctx) {
            String key = String.valueOf(productId);
            for (int retry = 0; retry < 8; retry++) {
                long expected = store.versionOf(P, key);
                Map<String, Object> current = store.findById(P, key).orElse(null);
                if (current == null) {
                    return;
                }
                Map<String, Object> restored = new LinkedHashMap<>(current);
                restored.put("stock", asLong(current.get("stock")) + quantity);
                if (store.casUpdate(P, key, expected, restored)) {
                    return;
                }
            }
        }

        private void casStore(String table, long id, Map<String, Object> record, BizContext ctx, int retries) {
            for (int retry = 0; retry < retries; retry++) {
                long expected = store.versionOf(table, String.valueOf(id));
                if (store.casUpdate(table, String.valueOf(id), expected, record)) {
                    return;
                }
            }
            throw new IllegalStateException("并发更新冲突，请重试: " + table + "/" + id);
        }

        private Map<String, Object> transitionOrder(long id, String from, String to, BizContext ctx) {
            Map<String, Object> order = requireOwned(O, id, ctx);
            if (!from.equals(order.get("status"))) {
                throw new IllegalArgumentException("仅 " + from + " 订单可执行此操作，当前状态: " + order.get("status"));
            }
            order.put("status", to);
            casStore(O, id, order, ctx, 3);
            return orderView(order);
        }

        private Map<String, Object> requireOwnedOrder(long id, BizContext ctx) {
            Map<String, Object> order = requireOwned(O, id, ctx);
            if (!isAdmin(ctx)) {
                requireSelf(order, ctx, "无权操作他人订单");
            }
            return order;
        }

        private List<Map<String, Object>> itemsOfOrder(long orderId, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> item : listTenant(I, ctx)) {
                if (asLong(item.get("order_id")) == orderId) {
                    out.add(item);
                }
            }
            out.sort(Comparator.comparingLong(r -> asLong(r.get("id"))));
            return out;
        }

        private List<Map<String, Object>> userCartItems(BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> item : listTenant(C, ctx)) {
                if (Objects.equals(String.valueOf(item.get("user_id")), ctx.userId())) {
                    out.add(item);
                }
            }
            out.sort(Comparator.comparingLong(r -> asLong(r.get("id"))));
            return out;
        }

        private Map<String, Object> defaultAddress(BizContext ctx) {
            for (Map<String, Object> a : userAddresses(ctx)) {
                if (Boolean.TRUE.equals(a.get("is_default"))) {
                    return a;
                }
            }
            return null;
        }

        private List<Map<String, Object>> userAddresses(BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> a : listTenant(A, ctx)) {
                if (Objects.equals(String.valueOf(a.get("user_id")), ctx.userId())) {
                    out.add(a);
                }
            }
            out.sort(Comparator.comparingLong(r -> asLong(r.get("id"))));
            return out;
        }

        private List<Map<String, Object>> userRefunds(BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : listTenant(RF, ctx)) {
                if (Objects.equals(String.valueOf(r.get("user_id")), ctx.userId())) {
                    out.add(r);
                }
            }
            out.sort(Comparator.comparingLong((Map<String, Object> r) -> asLong(r.get("id"))).reversed());
            return out;
        }

        private static Map<String, Object> addressView(Map<String, Object> a, BizContext ctx) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(a.get("id")));
            out.put("receiver", a.get("receiver"));
            out.put("detail", a.get("detail"));
            out.put("isDefault", Boolean.TRUE.equals(a.get("is_default")));
            if (seesSensitive(ctx)) {
                out.put("phone", a.get("phone"));
            }
            return out;
        }

        private static Map<String, Object> couponView(Map<String, Object> c) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(c.get("id")));
            out.put("code", c.get("code"));
            out.put("discountCents", asLong(c.get("discount_cents")));
            out.put("minSpendCents", asLong(c.get("min_spend_cents")));
            out.put("status", c.get("status"));
            return out;
        }

        private static Map<String, Object> refundView(Map<String, Object> r) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(r.get("id")));
            out.put("orderId", asLong(r.get("order_id")));
            out.put("amountCents", asLong(r.get("amount_cents")));
            out.put("reason", r.get("reason"));
            out.put("status", r.get("status"));
            out.put("createdAt", asLong(r.get("created_at")));
            return out;
        }

        private Map<String, Object> findCartItem(long productId, BizContext ctx) {
            for (Map<String, Object> item : userCartItems(ctx)) {
                if (asLong(item.get("product_id")) == productId) {
                    return item;
                }
            }
            return null;
        }

        private void assertSkuUnique(String sku, long excludeId, BizContext ctx) {
            for (Map<String, Object> p : listTenant(P, ctx)) {
                if (sku.equals(p.get("sku")) && asLong(p.get("id")) != excludeId) {
                    throw new IllegalArgumentException("SKU 已存在: " + sku);
                }
            }
        }

        private Map<String, Object> normalizeProduct(Map<String, Object> input,
                                                     Map<String, Object> existing, BizContext ctx) {
            String sku = text(input.get("sku"), "SKU");
            String name = text(input.get("name"), "商品名称");
            String category = upper(input.get("category"));
            if (!CATEGORIES.contains(category)) {
                throw new IllegalArgumentException("分类必须为 " + CATEGORIES);
            }
            long price = asLong(input.get("price_cents"));
            if (price < 1 || price > 100_000_000L) {
                throw new IllegalArgumentException("售价(分)必须在 1~100000000 之间");
            }
            long cost = input.get("cost_price_cents") == null ? 0L : asLong(input.get("cost_price_cents"));
            if (cost < 0) {
                throw new IllegalArgumentException("成本价不得为负");
            }
            long stock = asLong(input.get("stock"));
            if (stock < 0 || stock > 1_000_000L) {
                throw new IllegalArgumentException("库存必须在 0~1000000 之间");
            }
            String status = input.get("status") == null || String.valueOf(input.get("status")).isBlank()
                    ? "ACTIVE" : upper(input.get("status"));
            if (!Set.of("ACTIVE", "OFF_SHELF").contains(status)) {
                throw new IllegalArgumentException("商品状态必须为 ACTIVE 或 OFF_SHELF");
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("tenant_id", ctx.tenantId());
            record.put("owner_user_id", ctx.userId());
            record.put("sku", sku);
            record.put("name", name);
            record.put("category", category);
            record.put("price_cents", price);
            record.put("cost_price_cents", cost);
            record.put("stock", stock);
            record.put("status", status);
            record.put("description", input.get("description") == null ? "" : String.valueOf(input.get("description")));
            if (existing != null && input.get("status") == null) {
                record.put("status", existing.get("status"));
            }
            return record;
        }

        private static Map<String, Object> product(String sku, String name, String category,
                                                   long priceCents, long costCents, long stock, String desc) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sku", sku);
            m.put("name", name);
            m.put("category", category);
            m.put("price_cents", priceCents);
            m.put("cost_price_cents", costCents);
            m.put("stock", stock);
            m.put("status", "ACTIVE");
            m.put("description", desc);
            return m;
        }

        private Map<String, Object> productView(Map<String, Object> p, BizContext ctx) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(p.get("id")));
            out.put("sku", p.get("sku"));
            out.put("name", p.get("name"));
            out.put("category", p.get("category"));
            out.put("priceCents", asLong(p.get("price_cents")));
            out.put("priceYuan", yuan(asLong(p.get("price_cents"))));
            out.put("stock", asLong(p.get("stock")));
            out.put("status", p.get("status"));
            out.put("description", p.get("description") == null ? "" : p.get("description"));
            out.put("createdAt", asLong(p.get("created_at")));
            if (seesSensitive(ctx)) {
                out.put("costPriceCents", asLong(p.get("cost_price_cents")));
            }
            return out;
        }

        private static Map<String, Object> cartItemView(Map<String, Object> item, Map<String, Object> product) {
            long qty = asLong(item.get("quantity"));
            long price = asLong(product.get("price_cents"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(item.get("id")));
            out.put("productId", asLong(product.get("id")));
            out.put("name", product.get("name"));
            out.put("sku", product.get("sku"));
            out.put("quantity", qty);
            out.put("priceCents", price);
            out.put("subtotalCents", qty * price);
            out.put("stock", asLong(product.get("stock")));
            out.put("status", product.get("status"));
            return out;
        }

        private static Map<String, Object> orderView(Map<String, Object> order) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(order.get("id")));
            out.put("orderNo", order.get("order_no"));
            out.put("status", order.get("status"));
            out.put("productCount", asLong(order.get("product_count")));
            out.put("totalCents", asLong(order.get("total_cents")));
            out.put("totalYuan", yuan(asLong(order.get("total_cents"))));
            out.put("address", order.get("address"));
            if (order.get("coupon_code") != null && !String.valueOf(order.get("coupon_code")).isBlank()) {
                out.put("couponCode", order.get("coupon_code"));
                out.put("discountCents", asLong(order.get("discount_cents")));
            }
            if (order.get("tracking_no") != null && !String.valueOf(order.get("tracking_no")).isBlank()) {
                out.put("trackingNo", order.get("tracking_no"));
            }
            out.put("createdAt", asLong(order.get("created_at")));
            out.put("paidAt", asLong(order.get("paid_at")));
            out.put("closedAt", asLong(order.get("closed_at")));
            return out;
        }

        private static Map<String, Object> orderItemView(Map<String, Object> item) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", asLong(item.get("id")));
            out.put("productId", asLong(item.get("product_id")));
            out.put("productName", item.get("product_name"));
            out.put("quantity", asLong(item.get("quantity")));
            out.put("unitPriceCents", asLong(item.get("unit_price_cents")));
            out.put("subtotalCents", asLong(item.get("subtotal_cents")));
            return out;
        }

        private static Map<String, Object> withIdAndTenant(Map<String, Object> record, long id, BizContext ctx) {
            Map<String, Object> copy = new LinkedHashMap<>(record);
            copy.put("id", id);
            copy.put("tenant_id", ctx.tenantId());
            return copy;
        }

        private void requireDeclaredRules(String model, Map<String, Object> record) {
            BusinessGateway gw = gateway;
            if (gw != null) {
                gw.validate(model, record);
            }
        }

        private void applyBatch(List<RecordOperation> ops) {
            if (ops.isEmpty()) {
                return;
            }
            try {
                store.batch(ops);
            } catch (UnsupportedOperationException fallback) {
                for (RecordOperation op : ops) {
                    switch (op.type()) {
                        case INSERT -> store.insert(op.model(), op.id(), op.record());
                        case UPDATE -> store.update(op.model(), op.id(), op.record());
                        case DELETE -> store.delete(op.model(), op.id());
                        default -> throw new IllegalStateException("Unknown op: " + op.type());
                    }
                }
            }
        }

        private static boolean isAdmin(BizContext ctx) {
            return "all".equals(ctx.attributes().get("hf.dataPerm"));
        }

        /** 敏感列（成本价/联系电话）仅对 columns:all 身份可见：运营(data:all)与买家均不可见。 */
        private static boolean seesSensitive(BizContext ctx) {
            return "all".equals(ctx.attributes().get("hf.columnPerm"));
        }

        private static void requireAdmin(BizContext ctx) {
            if (!isAdmin(ctx)) {
                throw new IllegalArgumentException("仅管理员可执行此操作");
            }
        }

        private static void requireSelf(Map<String, Object> record, BizContext ctx, String message) {
            if (!Objects.equals(String.valueOf(record.get("user_id")), ctx.userId())) {
                throw new IllegalArgumentException(message);
            }
        }

        private static void requireActive(Map<String, Object> product) {
            if (!"ACTIVE".equals(product.get("status"))) {
                throw new IllegalArgumentException("商品已下架: " + product.get("sku"));
            }
        }

        private static void requireQuantity(long quantity) {
            if (quantity < 1 || quantity > 99) {
                throw new IllegalArgumentException("数量必须在 1~99 之间");
            }
        }

        private Map<String, Object> requireOwned(String table, long id, BizContext ctx) {
            Map<String, Object> record = store.findById(table, String.valueOf(id))
                    .orElseThrow(() -> new IllegalArgumentException("记录不存在: " + id));
            if (!Objects.equals(String.valueOf(record.get("tenant_id")), ctx.tenantId())) {
                throw new IllegalArgumentException("记录不存在或无权访问: " + id);
            }
            return new LinkedHashMap<>(record);
        }

        private List<Map<String, Object>> listTenant(String table, BizContext ctx) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : store.findAll(table)) {
                if (Objects.equals(String.valueOf(r.get("tenant_id")), ctx.tenantId())) {
                    out.add(r);
                }
            }
            return out;
        }

        private static long maxId(RecordStorePort store, String table) {
            long max = 0;
            for (Map<String, Object> r : store.findAll(table)) {
                max = Math.max(max, asLong(r.get("id")));
            }
            return max;
        }

        private static String yuan(long cents) {
            return String.format(Locale.ROOT, "%.2f", cents / 100.0);
        }

        private static String upper(Object value) {
            return value == null ? "" : String.valueOf(value).trim().toUpperCase(Locale.ROOT);
        }

        private static String text(Object value, String name) {
            if (value == null || String.valueOf(value).trim().isEmpty()) {
                throw new IllegalArgumentException(name + "不能为空");
            }
            return String.valueOf(value).trim();
        }

        private static long asLong(Object value) {
            if (value instanceof Number n) {
                return n.longValue();
            }
            if (value instanceof String s && !s.isBlank()) {
                try {
                    return Long.parseLong(s.trim());
                } catch (NumberFormatException ignored) {
                    return 0L;
                }
            }
            return 0L;
        }
    }
}
