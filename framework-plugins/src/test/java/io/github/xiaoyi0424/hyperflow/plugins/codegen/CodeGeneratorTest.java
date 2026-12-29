package io.github.xiaoyi0424.hyperflow.plugins.codegen;

import io.github.xiaoyi0424.hyperflow.metadata.compile.ExecutionPlan;
import io.github.xiaoyi0424.hyperflow.metadata.compile.ModelCompiler;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldDef;
import io.github.xiaoyi0424.hyperflow.metadata.model.FieldType;
import io.github.xiaoyi0424.hyperflow.metadata.model.ModelDef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CodeGeneratorTest {

    @Test
    void generatesReadableEntitySource() {
        ExecutionPlan plan = new ModelCompiler().compile(new ModelDef("Order", 1, false, null, 0,
                List.of(
                        FieldDef.pk("id", FieldType.LONG),
                        FieldDef.of("amount", FieldType.DECIMAL).required(),
                        FieldDef.of("paid", FieldType.BOOLEAN))));
        String source = new CodeGenerator().generateEntity(plan);
        assertTrue(source.contains("public record Order"));
        assertTrue(source.contains("Long id"));
        assertTrue(source.contains("java.math.BigDecimal amount"));
        assertTrue(source.contains("Boolean paid"));
        assertTrue(source.contains("v1"));
    }
}
