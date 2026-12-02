package com.platform.domain.integration;

/** Vector similarity of a vector database index. Fixed at collection creation. */
public enum Similarity {
    COSINE,
    DOT_PRODUCT,
    EUCLIDEAN
}
