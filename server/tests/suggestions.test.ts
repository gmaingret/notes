import { describe, it, expect, vi } from 'vitest';
import { getSuggestions } from '../src/services/suggestionService.js';

describe('getSuggestions', () => {
  it('maps rows and scopes the query to the user and document', async () => {
    const execute = vi.fn().mockResolvedValue({ rows: [{ content: 'milk', count: '7' }, { content: 'pain', count: 2 }] });
    const result = await getSuggestions('user-1', 'doc-1', 5, { execute } as never);

    expect(result).toEqual([{ content: 'milk', count: 7 }, { content: 'pain', count: 2 }]);
    const query = execute.mock.calls[0][0];
    const params = JSON.stringify(query.queryChunks ?? query);
    expect(params).toContain('user-1');
    expect(params).toContain('doc-1');
  });
});
