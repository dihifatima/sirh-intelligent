package ma.sirh.backend.shared;

/** Embedding model and dimensions shared by the ingestion and search pipelines. */
public final class EmbeddingContract {
    public static final String MODEL = "qwen/qwen3-embedding-8b";
    public static final int DIMENSIONS = 4096;

    private EmbeddingContract() {}
}
