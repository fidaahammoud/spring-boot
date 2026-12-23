/** RFC 9457 problem returned by the business services (`application/problem+json`). */
export interface ProblemDetails {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  /** Added by the services for Bean Validation errors: field -> message. */
  errors?: Record<string, string>;
}
