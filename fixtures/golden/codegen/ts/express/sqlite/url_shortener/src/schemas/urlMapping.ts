import { z } from 'zod';

export const UrlMappingCreateSchema = z.object({
  code: z.string().regex(new RegExp("^[a-zA-Z0-9]+$", "u")).refine(s => Array.from(s).length >= 6),
  url: z.string().regex(new RegExp("^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$", "u")).refine(s => Array.from(s).length >= 1),
  created_at: z.coerce.date(),
  click_count: z.number().int().gte(0),
});

export type UrlMappingCreate = z.infer<typeof UrlMappingCreateSchema>;

export const ShortenRequestSchema = z.object({
  url: z.string().regex(new RegExp("^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$", "u")).refine(s => Array.from(s).length >= 1),
});

export type ShortenRequest = z.infer<typeof ShortenRequestSchema>;

