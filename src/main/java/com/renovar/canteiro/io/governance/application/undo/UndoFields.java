package com.renovar.canteiro.io.governance.application.undo;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** Monta a comparação entre dois estados, só com os campos diferentes. */
public final class UndoFields {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final Map<String, Object> current;
    private final Map<String, Object> target;
    private final List<UndoHandler.Field> fields = new ArrayList<>();

    public UndoFields(Map<String, Object> current, Map<String, Object> target) {
        this.current = current;
        this.target = target;
    }

    public UndoFields text(String key, String label) {
        return text(key, label, UnaryOperator.identity());
    }

    public UndoFields text(String key, String label, UnaryOperator<String> format) {
        Object now = current.get(key);
        Object then = target.get(key);
        if (!Objects.equals(now, then)) {
            fields.add(new UndoHandler.Field(label, now == null ? null : format.apply(now.toString()),
                    then == null ? null : format.apply(then.toString()), null));
        }
        return this;
    }

    public UndoFields date(String key, String label) {
        return text(key, label, value -> LocalDate.parse(value).format(DATE));
    }

    public UndoFields choice(String key, String label, Map<String, String> labels) {
        return text(key, label, value -> labels.getOrDefault(value, value));
    }

    public UndoFields active(String key) {
        return choice(key, "Situação", Map.of("true", "Ativo", "false", "Inativo"));
    }

    public List<UndoHandler.Field> list() {
        return List.copyOf(fields);
    }
}
