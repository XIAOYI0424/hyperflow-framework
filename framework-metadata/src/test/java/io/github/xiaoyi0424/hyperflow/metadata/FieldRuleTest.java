package io.github.xiaoyi0424.hyperflow.metadata;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldRule;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.RelationDef;
import io.github.xiaoyi0424.hyperflow.metadata.validation.ModelValidator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FieldRuleTest {

    private static ModelDef productModel() {
        return new ModelDef("Product", 1, true, "owner_user_id", 30, List.of(
                FieldDef.pk("id", FieldType.LONG),
                FieldDef.of("tenant_id", FieldType.STRING).required(),
                FieldDef.of("owner_user_id", FieldType.STRING).required(),
                FieldDef.of("name", FieldType.STRING).required(),
                FieldDef.of("price", FieldType.DECIMAL).required()))
                .withFieldRule("price", new FieldRule(0.01, 1000.0, null, null, null, null))
                .withFieldRule("name", new FieldRule(null, null, null, "^[a-z]+$", 1, 10));
    }

    @Test
    void invalidRuleDefinitionsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(10.0, 1.0, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(null, null, null, null, -1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(null, null, null, null, null, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(null, null, null, null, 5, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(null, null, null, "[", null, null));
    }

    @Test
    void ruleValidationChecksEnumRangeLengthAndPattern() {
        FieldRule numeric = new FieldRule(1.0, 10.0, null, null, null, null);
        numeric.validate("price", null);
        numeric.validate("price", 5);
        assertThrows(IllegalArgumentException.class, () -> numeric.validate("price", 0.5));
        assertThrows(IllegalArgumentException.class, () -> numeric.validate("price", 11));
        assertTrue(numeric.hasNumericBound());
        assertFalse(numeric.hasTextConstraint());

        FieldRule enumRule = new FieldRule(null, null, Set.of("PENDING", "PAID"), null, null, null);
        enumRule.validate("status", "PENDING");
        assertThrows(IllegalArgumentException.class, () -> enumRule.validate("status", "BAD"));

        FieldRule patternOnly = new FieldRule(null, null, Set.of(), "^[a-z]+$", null, null);
        patternOnly.validate("name", "abc");
        assertThrows(IllegalArgumentException.class, () -> patternOnly.validate("name", "AB"));
        assertTrue(patternOnly.hasTextConstraint());

        FieldRule lengthOnly = new FieldRule(null, null, null, null, 2, 4);
        lengthOnly.validate("name", "abc");
        assertThrows(IllegalArgumentException.class, () -> lengthOnly.validate("name", "a"));
        assertThrows(IllegalArgumentException.class, () -> lengthOnly.validate("name", "abcde"));
        assertThrows(IllegalArgumentException.class,
                () -> new FieldRule(null, null, Set.of("A"), "^[a-z]+$", 2, 4).validate("name", "abcd"));
    }

    @Test
    void modelRulesAreCompiledAndValidated() {
        ExecutionPlan plan = new ModelCompiler().compile(productModel());
        assertTrue(plan.fieldRule("price").isPresent());
        assertEquals(0.01, plan.fieldRule("price").orElseThrow().min());
        assertTrue(plan.fieldRule("missing").isEmpty());
        assertFalse(plan.fieldRules().isEmpty());

        ModelDef plain = new ModelDef("Plain", 1, false, null, 0,
                List.of(FieldDef.pk("id", FieldType.LONG)));
        assertTrue(plain.fieldRules().isEmpty());

        ModelDef badField = productModel().withFieldRule("ghost",
                new FieldRule(1.0, 2.0, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(badField));

        ModelDef numericOnString = productModel().withFieldRule("name",
                new FieldRule(1.0, 2.0, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(numericOnString));

        ModelDef textOnNumber = productModel().withFieldRule("price",
                new FieldRule(null, null, null, "^a$", null, null));
        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(textOnNumber));

        ModelDef enumOnNumber = productModel().withFieldRule("price",
                new FieldRule(null, null, Set.of("A"), null, null, null));
        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(enumOnNumber));
    }

    @Test
    void relationsAreCompiledAndValidated() {
        ModelDef withRelation = productModel()
                .withRelation(RelationDef.oneToMany("items", "Product", "ProductItem", "product_id"));
        ExecutionPlan plan = new ModelCompiler().compile(withRelation);
        assertEquals(1, plan.relations().size());
        assertEquals("product_id", plan.relation("items").orElseThrow().childForeignKey());
        assertTrue(plan.relation("absent").isEmpty());

        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(
                productModel().withRelation(RelationDef.oneToMany("items", "WrongParent", "Item", "pid"))));
        assertThrows(IllegalArgumentException.class, () -> ModelValidator.validate(
                productModel().withRelation(new RelationDef("items", "Product", "Item", "pid", "ghost_key"))));
    }
}
