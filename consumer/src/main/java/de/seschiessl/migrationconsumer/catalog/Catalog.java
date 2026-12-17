package de.seschiessl.migrationconsumer.catalog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.sql.DataSource;

/**
 * The tables of the target, read from its catalog: columns, primary keys and the order of the foreign keys. Nothing about the
 * schema of the application is written down here, so the consumer works for every schema whose types it can handle.
 */
public final class Catalog {

    private final Map<String, TableInfo> tables;
    private final List<String> loadOrder;
    private final Map<String, Set<String>> parents;
    private final Set<String> selfReferencing;
    private final Map<String, List<SelfReference>> selfReferences;

    /**
     * A foreign key of a table to its own primary key, on one column each ({@code folder.parent_id} to {@code folder.id}): a row can only be
     * written when the row that it refers to is on the target (or comes before it in the same batch), so the snapshot loader orders the rows of
     * such a table by it in memory instead of letting the insert fail.
     */
    public record SelfReference(String column, String keyColumn) {
    }

    private Catalog(Map<String, TableInfo> tables, List<String> loadOrder, Map<String, Set<String>> parents, Set<String> selfReferencing,
                    Map<String, List<SelfReference>> selfReferences) {
        this.tables = tables;
        this.loadOrder = loadOrder;
        this.parents = parents;
        this.selfReferencing = selfReferencing;
        this.selfReferences = selfReferences;
    }

    /**
     * @param schemas  the schemas whose tables are migrated
     * @param excluded tables ({@code schema.name}) that are not migrated (the history of Flyway)
     */
    public static Catalog load(DataSource dataSource, Collection<String> schemas, Collection<String> excluded) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            Map<String, List<ColumnInfo>> columns = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    select n.nspname, c.relname, a.attname, format_type(a.atttypid, a.atttypmod), a.attidentity <> '', a.attgenerated <> ''
                    from pg_attribute a
                    join pg_class c on c.oid = a.attrelid
                    join pg_namespace n on n.oid = c.relnamespace
                    where c.relkind in ('r', 'p') and n.nspname::text = any (?) and a.attnum > 0 and not a.attisdropped
                    order by n.nspname, c.relname, a.attnum""")) {
                ps.setArray(1, c.createArrayOf("text", schemas.toArray()));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString(1) + "." + rs.getString(2);
                        if (excluded.contains(id)) {
                            continue;
                        }
                        columns.computeIfAbsent(id, k -> new ArrayList<>())
                                .add(new ColumnInfo(rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getBoolean(6)));
                    }
                }
            }

            Map<String, List<String>> keys = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    select n.nspname, c.relname, a.attname
                    from pg_index i
                    join pg_class c on c.oid = i.indrelid
                    join pg_namespace n on n.oid = c.relnamespace
                    cross join lateral unnest(i.indkey) with ordinality as k (attnum, ord)
                    join pg_attribute a on a.attrelid = c.oid and a.attnum = k.attnum
                    where i.indisprimary and n.nspname::text = any (?)
                    order by n.nspname, c.relname, k.ord""")) {
                ps.setArray(1, c.createArrayOf("text", schemas.toArray()));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        keys.computeIfAbsent(rs.getString(1) + "." + rs.getString(2), k -> new ArrayList<>()).add(rs.getString(3));
                    }
                }
            }

            Map<String, TableInfo> tables = new LinkedHashMap<>();
            for (Map.Entry<String, List<ColumnInfo>> e : columns.entrySet()) {
                String[] parts = e.getKey().split("\\.", 2);
                List<String> key = keys.getOrDefault(e.getKey(), List.of());
                if (key.isEmpty()) {
                    throw new IllegalStateException("The table " + e.getKey() + " has no primary key: the consumer cannot identify its rows");
                }
                tables.put(e.getKey(), new TableInfo(parts[0], parts[1], List.copyOf(e.getValue()), List.copyOf(key)));
            }

            // child -> the tables that it references (self references and tables that are not migrated do not count)
            Map<String, Set<String>> parents = new TreeMap<>();
            Set<String> selfReferencing = new TreeSet<>();
            tables.keySet().forEach(t -> parents.put(t, new TreeSet<>()));
            try (PreparedStatement ps = c.prepareStatement("""
                    select cn.nspname, c.relname, pn.nspname, p.relname
                    from pg_constraint k
                    join pg_class c on c.oid = k.conrelid
                    join pg_namespace cn on cn.oid = c.relnamespace
                    join pg_class p on p.oid = k.confrelid
                    join pg_namespace pn on pn.oid = p.relnamespace
                    where k.contype = 'f' and cn.nspname::text = any (?)""")) {
                ps.setArray(1, c.createArrayOf("text", schemas.toArray()));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String child = rs.getString(1) + "." + rs.getString(2);
                        String parent = rs.getString(3) + "." + rs.getString(4);
                        if (child.equals(parent) && parents.containsKey(child)) {
                            selfReferencing.add(child);
                        } else if (parents.containsKey(child) && parents.containsKey(parent)) {
                            parents.get(child).add(parent);
                        }
                    }
                }
            }
            Map<String, List<SelfReference>> selfReferences = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("""
                    select n.nspname, c.relname, ca.attname, pa.attname
                    from pg_constraint k
                    join pg_class c on c.oid = k.conrelid
                    join pg_namespace n on n.oid = c.relnamespace
                    join pg_attribute ca on ca.attrelid = k.conrelid and ca.attnum = k.conkey[1]
                    join pg_attribute pa on pa.attrelid = k.confrelid and pa.attnum = k.confkey[1]
                    where k.contype = 'f' and k.conrelid = k.confrelid and cardinality(k.conkey) = 1 and n.nspname::text = any (?)""")) {
                ps.setArray(1, c.createArrayOf("text", schemas.toArray()));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString(1) + "." + rs.getString(2);
                        TableInfo table = tables.get(id);
                        // only a reference to the whole key of the table can be ordered by the keys that are loaded
                        if (table != null && table.keyColumns().equals(List.of(rs.getString(4)))) {
                            selfReferences.computeIfAbsent(id, k -> new ArrayList<>()).add(new SelfReference(rs.getString(3), rs.getString(4)));
                        }
                    }
                }
            }
            return new Catalog(tables, topologicalOrder(parents), parents, selfReferencing, selfReferences);
        }
    }

    /** Parents before their children; tables without a relation in the order of their names, so that it is the same every time. */
    static List<String> topologicalOrder(Map<String, Set<String>> parents) {
        List<String> order = new ArrayList<>();
        Set<String> done = new LinkedHashSet<>();
        while (done.size() < parents.size()) {
            boolean progress = false;
            for (Map.Entry<String, Set<String>> e : parents.entrySet()) {
                if (!done.contains(e.getKey()) && done.containsAll(e.getValue())) {
                    done.add(e.getKey());
                    order.add(e.getKey());
                    progress = true;
                    break; // start again from the front: the order stays by name wherever the foreign keys allow it
                }
            }
            if (!progress) {
                throw new IllegalStateException("The foreign keys of the tables " + parents.keySet().stream().filter(t -> !done.contains(t)).toList()
                        + " form a cycle between tables: there is no order to load them in");
            }
        }
        return List.copyOf(order);
    }

    public TableInfo table(String schema, String name) {
        TableInfo t = tables.get(schema + "." + name);
        if (t == null) {
            throw new IllegalStateException("The table " + schema + "." + name + " does not exist on the target (or is not migrated)");
        }
        return t;
    }

    public Collection<TableInfo> tables() {
        return tables.values();
    }

    /** The ids of the tables, parents before their children: the order of the snapshot. */
    public List<String> loadOrder() {
        return loadOrder;
    }

    /** The tables that a table references (not itself): all of them have to be loaded before it. */
    public Set<String> parentsOf(String tableId) {
        return parents.getOrDefault(tableId, Set.of());
    }

    /** A table with a foreign key to itself (folder, message): its rows of one snapshot can come in any order. */
    public boolean isSelfReferencing(String tableId) {
        return selfReferencing.contains(tableId);
    }

    /** The self references of a table that can be ordered in memory (see {@link SelfReference}), empty if there are none. */
    public List<SelfReference> selfReferences(String tableId) {
        return selfReferences.getOrDefault(tableId, List.of());
    }

    /** Columns whose type the consumer cannot take from Debezium's JSON without a schema (see {@link ValueBinder}). */
    public List<String> unsupportedColumns() {
        List<String> problems = new ArrayList<>();
        for (TableInfo t : tables.values()) {
            for (ColumnInfo col : t.columns()) {
                String reason = ValueBinder.unsupportedReason(col.type());
                if (reason != null) {
                    problems.add(t.id() + "." + col.name() + " (" + col.type() + "): " + reason);
                }
            }
        }
        return problems;
    }
}
