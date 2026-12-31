import { expect, test } from '@playwright/test';
import { createHash, randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { item, openDrive, register, upload } from './support';

test('organize, version, search and restore files', async ({ browser }) => {
  const { page } = await register(browser, 'Anna');
  await openDrive(page);
  await page.getByRole('button', { name: 'New folder' }).click();
  await page.getByRole('dialog').getByLabel('Name').fill('Reports');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await upload(page, 'notes.txt', Buffer.from('The platypus budget is final'), 'text/plain');
  await item(page, 'notes.txt', 'Move');
  await page.getByRole('dialog').getByRole('button', { name: 'Reports' }).click();
  await page.getByRole('button', { name: 'Move here' }).click();
  await expect(page.getByRole('row').getByRole('link', { name: 'notes.txt' })).toBeHidden();
  await page.getByRole('link', { name: 'Reports' }).click();
  await page.getByRole('link', { name: 'notes.txt' }).click();
  await expect(page.getByText('The platypus budget is final')).toBeVisible();

  await page.getByTestId('version-input').setInputFiles({ name: 'notes.txt', mimeType: 'text/plain', buffer: Buffer.from('Second text') });
  await expect(page.getByText('Second text')).toBeVisible();
  await page.getByRole('listitem').filter({ hasText: 'Version 1' }).getByRole('button', { name: 'Restore' }).click();
  await expect(page.getByText('restored from version 1')).toBeVisible();
  await expect(page.getByText('The platypus budget is final')).toBeVisible();
  await page.getByLabel('Add a comment').fill('Looks good');
  await page.getByRole('button', { name: 'Comment', exact: true }).click();
  await expect(page.getByText('Looks good')).toBeVisible();

  await page.getByRole('searchbox', { name: 'Search files' }).fill('platypus');
  await page.keyboard.press('Enter');
  // The index follows the restored version a few seconds later.
  await expect(async () => {
    await page.reload();
    await expect(page.getByRole('row').getByRole('link', { name: 'notes.txt' })).toBeVisible({ timeout: 3000 });
  }).toPass({ timeout: 30_000 });
  await item(page, 'notes.txt', 'Move to recycle bin');
  await page.getByRole('dialog').getByRole('button', { name: 'Move to recycle bin' }).click();
  await expect(page.getByText('Nothing matches.')).toBeVisible();
  await page.getByRole('link', { name: 'Recycle bin' }).click();
  await page.getByRole('button', { name: 'Restore' }).click();
  await expect(page.getByText('The recycle bin is empty.')).toBeVisible();
});

test('an upload survives a lost connection, a reload and a download gives the same bytes', async ({ browser }) => {
  const { page } = await register(browser, 'Ben');
  await openDrive(page);
  const content = randomBytes(40 * 1024 * 1024 + 123);
  const file = { name: 'large.bin', mimeType: 'application/octet-stream', buffer: content };
  // The connection breaks for good after two parts.
  let parts = 0;
  await page.route('**/api/v1/uploads/*/parts/*', (route) => (++parts > 2 ? route.abort() : route.continue()));
  await page.getByTestId('file-input').setInputFiles(file);
  await expect(page.getByRole('region', { name: 'Uploads' }).getByRole('button', { name: 'Pause' })).toBeVisible();
  await expect.poll(() => parts).toBeGreaterThan(3);
  await page.reload();
  await page.unroute('**/api/v1/uploads/*/parts/*');
  const sent: string[] = [];
  page.on('request', (r) => { if (r.method() === 'PUT') sent.push(r.url()); });
  await page.getByLabel('Choose the file to continue').setInputFiles(file);
  await expect(page.getByRole('row').getByRole('link', { name: 'large.bin' })).toBeVisible();
  expect(sent.length).toBe(4); // six parts, two had arrived before
  await page.getByRole('row').getByRole('link', { name: 'large.bin' }).click();
  await expect(page.getByRole('button', { name: 'Download' }).first()).toBeEnabled();
  const downloading = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download' }).first().click();
  const saved = await readFile(await (await downloading).path());
  const hash = (b: Buffer) => createHash('sha256').update(b).digest('hex');
  expect(hash(saved)).toBe(hash(content));
});

test('malware never becomes available', async ({ browser }) => {
  const { page } = await register(browser, 'Cem');
  await openDrive(page);
  await upload(page, 'invoice.txt', Buffer.from('X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-' + 'ANTIVIRUS-TEST-FILE!$H+H*'));
  await expect(page.getByRole('row').getByText('Blocked')).toBeVisible();
  await page.getByRole('row').getByRole('link', { name: 'invoice.txt' }).click();
  await expect(page.getByRole('button', { name: 'Download' }).first()).toBeDisabled();
});

test('a PDF and a picture get previews', async ({ browser }) => {
  const { page } = await register(browser, 'Dana');
  await openDrive(page);
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');
  await upload(page, 'dot.png', png, 'image/png');
  const pdf = '%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj 2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj 3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>endobj 4 0 obj<</Length 44>>stream\nBT /F1 18 Tf 20 100 Td (Hello preview) Tj ET\nendstream endobj 5 0 obj<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>endobj trailer<</Root 1 0 R>>';
  await upload(page, 'page.pdf', Buffer.from(pdf), 'application/pdf');
  for (const name of ['dot.png', 'page.pdf']) {
    await openDrive(page);
    await page.getByRole('row').getByRole('link', { name }).click();
    await expect(page.getByRole('img', { name: `Preview of ${name}` })).toBeVisible();
  }
});
