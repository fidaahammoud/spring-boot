/** Case- and accent-insensitive "contains" used by the list searches. */
export function normalize(value: string | number | null | undefined): string {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .trim();
}

export function matches(query: string, ...fields: (string | number | null | undefined)[]): boolean {
  const q = normalize(query);
  return !q || fields.some((field) => normalize(field).includes(q));
}

/** "Adam Smith" -> "AS" (avatar initials). */
export function initials(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  const letters =
    parts.length > 1 ? parts[0][0] + parts[parts.length - 1][0] : (parts[0] ?? '?').slice(0, 2);
  return letters.toUpperCase();
}
