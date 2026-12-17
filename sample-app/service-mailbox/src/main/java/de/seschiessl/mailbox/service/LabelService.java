package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.api.model.Label;
import de.seschiessl.mailbox.api.model.LabelCreate;
import de.seschiessl.mailbox.domain.LabelEntity;
import de.seschiessl.mailbox.domain.Repositories;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LabelService {

    private final Repositories.Labels labels;
    private final JdbcClient jdbc;
    private final Access access;

    public LabelService(Repositories.Labels labels, JdbcClient jdbc, Access access) {
        this.labels = labels;
        this.jdbc = jdbc;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public List<Label> list(long userId) {
        access.requireMailbox(userId);
        return jdbc.sql("SELECT id, name, color FROM label WHERE user_id = :id ORDER BY id")
                .param("id", userId)
                .query((rs, n) -> toLabel(rs.getLong("id"), rs.getString("name"), rs.getString("color")))
                .list();
    }

    @Transactional
    public Label create(long userId, LabelCreate in) {
        access.requireMailbox(userId);
        LabelEntity entity = new LabelEntity();
        entity.setUserId(userId);
        entity.setName(in.getName());
        entity.setColor(in.getColor());
        entity = labels.saveAndFlush(entity);
        return toLabel(entity.getId(), entity.getName(), entity.getColor());
    }

    private static Label toLabel(long id, String name, String color) {
        Label label = new Label();
        label.setId(id);
        label.setName(name);
        label.setColor(color);
        return label;
    }
}
