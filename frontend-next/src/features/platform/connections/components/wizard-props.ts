/** Props every connection wizard (language model / reranker / vector DB) receives from the route. */
export interface ConnectionWizardProps {
  orgId: string;
  projectId: string;
  /** Backend provider enum, upper-case (`OPENAI`, `QDRANT`). */
  provider: string;
  /** Present in manage mode (`models/connections/[connectionId]`): load + edit, PUT on save. */
  connectionId?: string;
  /** `/orgs/{orgId}/projects/{projectId}/models` — where Cancel / save lands. */
  backHref: string;
}
