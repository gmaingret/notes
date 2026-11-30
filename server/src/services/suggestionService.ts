import { db as defaultDb } from '../../db/index.js';
import type { DB } from '../../db/index.js';
import { sql } from 'drizzle-orm';

export type Suggestion = { content: string; count: number };

/**
 * Items the user has put in this document before — including ones since ticked
 * and deleted — most frequent first. Powers "add again" chips for recurring
 * lists such as groceries. Items currently on the list (not deleted, not ticked)
 * are left out; matching is case- and accent-insensitive.
 */
export async function getSuggestions(
  userId: string,
  documentId: string,
  limit = 30,
  dbInstance: DB = defaultDb
): Promise<Suggestion[]> {
  const result = await dbInstance.execute(sql`
    WITH items AS (
      SELECT btrim(content) AS content,
             lower(f_unaccent(btrim(content))) AS norm,
             deleted_at IS NULL AND NOT is_complete AS on_list,
             created_at
      FROM bullets
      WHERE user_id = ${userId}
        AND document_id = ${documentId}
        AND parent_id IS NULL
        AND btrim(content) <> ''
        AND length(content) <= 80
    )
    SELECT (array_agg(content ORDER BY created_at DESC))[1] AS content,
           count(*)::int AS count
    FROM items
    GROUP BY norm
    HAVING NOT bool_or(on_list)
    ORDER BY count(*) DESC, max(created_at) DESC
    LIMIT ${limit}
  `);
  return (result.rows as Suggestion[]).map(r => ({ content: r.content, count: Number(r.count) }));
}
