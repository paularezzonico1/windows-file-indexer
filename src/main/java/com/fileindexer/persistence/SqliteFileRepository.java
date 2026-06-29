package com.fileindexer.persistence;

import com.fileindexer.model.FileMetadata;

import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * SQLite-backed {@link FileRepository} (via sqlite-jdbc).
 *
 * <p>Holds a single long-lived JDBC connection — SQLite is an embedded, file-based
 * engine, so a connection pool would add no value. The {@code files} table is keyed
 * by absolute path, with secondary indexes on {@code file_type} and {@code modified_at}
 * to keep type/recency queries fast. Snapshotting uses a single transaction and a
 * batched {@code INSERT OR REPLACE} for throughput.
 */
public final class SqliteFileRepository implements FileRepository {

    private static final String CREATE_TABLE =
            "CREATE TABLE IF NOT EXISTS files ("
                    + "path TEXT PRIMARY KEY, "
                    + "size INTEGER NOT NULL, "
                    + "modified_at INTEGER NOT NULL, "
                    + "checksum TEXT NOT NULL, "
                    + "file_type TEXT NOT NULL, "
                    + "indexed_at INTEGER NOT NULL)";

    private static final String CREATE_TYPE_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_files_file_type ON files(file_type)";

    private static final String CREATE_MODIFIED_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_files_modified_at ON files(modified_at)";

    private static final String UPSERT =
            "INSERT OR REPLACE INTO files(path, size, modified_at, checksum, file_type, indexed_at) "
                    + "VALUES(?, ?, ?, ?, ?, ?)";

    private final Connection connection;

    /** Opens (or creates) the SQLite database at the given filesystem path. */
    public SqliteFileRepository(String dbPath) {
        try {
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            this.connection.setAutoCommit(true);
        } catch (SQLException e) {
            throw new PersistenceException("Failed to open SQLite database at " + dbPath, e);
        }
    }

    @Override
    public void initialize() {
        try (Statement st = connection.createStatement()) {
            st.executeUpdate(CREATE_TABLE);
            st.executeUpdate(CREATE_TYPE_INDEX);
            st.executeUpdate(CREATE_MODIFIED_INDEX);
        } catch (SQLException e) {
            throw new PersistenceException("Failed to initialize schema", e);
        }
    }

    @Override
    public void save(FileMetadata metadata) {
        try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
            bind(ps, metadata);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("Failed to save " + metadata.path(), e);
        }
    }

    @Override
    public void saveAll(Collection<FileMetadata> metadata) {
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
                for (FileMetadata m : metadata) {
                    bind(ps, m);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            connection.commit();
        } catch (SQLException e) {
            rollbackQuietly();
            throw new PersistenceException("Failed to snapshot index", e);
        } finally {
            restoreAutoCommit();
        }
    }

    @Override
    public List<FileMetadata> loadAll() {
        List<FileMetadata> result = new ArrayList<>();
        String sql = "SELECT path, size, modified_at, checksum, file_type FROM files";
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                result.add(new FileMetadata(
                        Paths.get(rs.getString("path")),
                        rs.getLong("size"),
                        rs.getLong("modified_at"),
                        rs.getString("checksum"),
                        rs.getString("file_type")));
            }
        } catch (SQLException e) {
            throw new PersistenceException("Failed to load index", e);
        }
        return result;
    }

    @Override
    public void deleteByPath(String path) {
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM files WHERE path = ?")) {
            ps.setString(1, Paths.get(path).toAbsolutePath().normalize().toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("Failed to delete " + path, e);
        }
    }

    @Override
    public long count() {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM files")) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            throw new PersistenceException("Failed to count rows", e);
        }
    }

    private static void bind(PreparedStatement ps, FileMetadata m) throws SQLException {
        ps.setString(1, m.path().toString());
        ps.setLong(2, m.size());
        ps.setLong(3, m.lastModifiedMillis());
        ps.setString(4, m.checksum());
        ps.setString(5, m.fileType());
        ps.setLong(6, System.currentTimeMillis());
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // best effort
        }
    }

    private void restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
            // best effort
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            throw new PersistenceException("Failed to close database", e);
        }
    }
}
