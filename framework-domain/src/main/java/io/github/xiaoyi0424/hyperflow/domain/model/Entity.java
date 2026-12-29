package io.github.xiaoyi0424.hyperflow.domain.model;

import java.util.Objects;

/**
 * 领域实体基类：纯业务内核，零框架依赖。
 *
 * @param <ID> 主键类型
 */
public abstract class Entity<ID> {
    private final ID id;

    protected Entity(ID id) {
        this.id = Objects.requireNonNull(id, "id");
    }

    public ID id() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        Entity<?> entity = (Entity<?>) o;
        return id.equals(entity.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(getClass(), id);
    }
}
