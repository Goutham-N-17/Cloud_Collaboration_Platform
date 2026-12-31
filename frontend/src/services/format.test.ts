import { expect, test } from 'vitest';
import { formatBytes, formatDuration, humanize } from './format';

test('formats sizes, durations and codes', () => {
  expect([0, 1023, 1536, 5 * 1024 ** 3, 250 * 1024 ** 2].map(formatBytes)).toEqual(['0 B', '1023 B', '1.5 KB', '5 GB', '250 MB']);
  expect([5, 65, 3661].map(formatDuration)).toEqual(['0:05', '1:05', '1:01:01']);
  expect(humanize('FILE_VIRUS_SCAN')).toBe('File virus scan');
});
