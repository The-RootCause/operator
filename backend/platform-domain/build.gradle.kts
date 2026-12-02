// Framework-free core domain types (Agent, Tool, FunctionDefinition, KnowledgeBase, ModelConfig, value
// objects like GitRef). No Spring, no JPA — kept dependency-light so every other module can
// depend on it without pulling in a framework.
dependencies {
    implementation(libs.jackson.databind)
}
