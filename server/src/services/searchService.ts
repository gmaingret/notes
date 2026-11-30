import { db } from '../../db/index.js';
import { bullets, documents } from '../../db/schema.js';
import { eq, and, isNull, ilike, sql, desc } from 'drizzle-orm';
import { escapeIlike } from './utils/escapeIlike.js';

/** Lowercase and strip diacritics, matching the f_unaccent() SQL function. */
export function normalizeSearchText(input: string): string {
  return input.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
}

/**
 * Search across a user's non-deleted bullets.
 *
 * - Accent-insensitive: "creme brulee" finds "Crème brûlée" (f_unaccent on both sides).
 * - Every word must appear, in any order: "lait amande" finds "amande + lait".
 * - Best matches first (trigram similarity), backed by bullets_content_trgm_idx.
 * - Chip prefixes (#, @, !) are stripped so "#milk" searches for "milk".
 *
 * Returns up to 50 results joined with document title.
 */
export async function searchBullets(
  userId: string,
  query: string
): Promise<Array<{ id: string; content: string; documentId: string; documentTitle: string }>> {
  const normalized = normalizeSearchText(query.replace(/^[#@!]+/, '').trim());
  const words = normalized.split(/\s+/).filter(Boolean);
  if (words.length === 0) return [];

  const unaccentedContent = sql`f_unaccent(${bullets.content})`;
  const wordConditions = words.map(w => ilike(unaccentedContent, `%${escapeIlike(w)}%`));

  return db
    .select({
      id: bullets.id,
      content: bullets.content,
      documentId: bullets.documentId,
      documentTitle: documents.title,
    })
    .from(bullets)
    .innerJoin(documents, eq(bullets.documentId, documents.id))
    .where(and(eq(bullets.userId, userId), isNull(bullets.deletedAt), ...wordConditions))
    .orderBy(desc(sql`similarity(${unaccentedContent}, ${normalized})`))
    .limit(50);
}
