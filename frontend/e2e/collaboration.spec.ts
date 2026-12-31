import { expect, test } from '@playwright/test';
import { item, openDrive, ready, register, team, upload } from './support';

test('share with a person, change and revoke access', async ({ browser }) => {
  const [anna, ben] = await Promise.all([register(browser, 'Anna'), register(browser, 'Ben')]);
  await openDrive(anna.page);
  await upload(anna.page, 'plan.txt', Buffer.from('The plan'), 'text/plain');
  await item(anna.page, 'plan.txt', 'Share');
  await anna.page.getByLabel('Username or email').fill(ben.name);
  await anna.page.getByRole('button', { name: 'Share', exact: true }).click();
  await expect(ben.page.getByText('Anna shared plan.txt with you')).toBeVisible();
  await ben.page.getByRole('link', { name: 'Shared with me' }).click();
  await ben.page.getByRole('row').getByRole('link', { name: 'plan.txt' }).click();
  await expect(ben.page.getByText('The plan')).toBeVisible();
  await expect(ben.page.getByLabel('Add a comment')).toBeHidden();
  await expect(ben.page.getByRole('button', { name: 'Upload new version' })).toBeHidden();
  await anna.page.getByRole('button', { name: 'Remove' }).click();
  await expect(anna.page.getByRole('button', { name: 'Remove' })).toBeHidden();
  await ben.page.reload();
  await expect(ben.page.getByRole('alert')).toContainText('not found');
});

test('a public link with a password works without an account until it is revoked', async ({ browser }) => {
  const anna = await register(browser, 'Anna');
  await openDrive(anna.page);
  await upload(anna.page, 'flyer.txt', Buffer.from('Welcome'), 'text/plain');
  await ready(anna.page);
  await item(anna.page, 'flyer.txt', 'Share');
  await anna.page.getByLabel('Password (optional)').fill('open sesame');
  await anna.page.getByRole('button', { name: 'Create link' }).click();
  const url = await anna.page.getByLabel('New link').inputValue();
  const guest = await (await browser.newContext()).newPage();
  await guest.goto(url);
  await guest.getByLabel('Password').fill('wrong');
  await guest.getByRole('button', { name: 'Open' }).click();
  await expect(guest.getByRole('alert')).toBeVisible();
  await guest.getByLabel('Password').fill('open sesame');
  await guest.getByRole('button', { name: 'Open' }).click();
  await expect(guest.getByRole('heading', { name: 'flyer.txt' })).toBeVisible();
  const download = guest.waitForEvent('download');
  await guest.getByRole('button', { name: 'Download' }).click();
  expect((await download).suggestedFilename()).toBe('flyer.txt');
  await anna.page.getByRole('button', { name: 'Revoke' }).click();
  await expect(anna.page.getByRole('button', { name: 'Revoke' })).toBeHidden();
  await guest.reload();
  await expect(guest.getByRole('alert')).toContainText('revoked');
});

test('a colleague works in a team workspace', async ({ browser }) => {
  const [anna, ben] = await Promise.all([register(browser, 'Anna'), register(browser, 'Ben')]);
  await team(anna, ben, 'Studio');
  await ben.page.getByRole('link', { name: 'Studio' }).click();
  await upload(ben.page, 'draft.txt', Buffer.from('Draft'), 'text/plain');
  await anna.page.getByRole('link', { name: 'Open files' }).click();
  await expect(anna.page.getByRole('row').getByRole('link', { name: 'draft.txt' })).toBeVisible();
});

test('keyboard and small screens', async ({ browser }) => {
  const { page } = await register(browser, 'Kim');
  await openDrive(page);
  await upload(page, 'a.txt', Buffer.from('a'), 'text/plain');
  await page.getByRole('button', { name: 'Actions for a.txt' }).focus();
  await page.keyboard.press('Enter');
  await expect(page.getByRole('menuitem').first()).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('menu')).toBeHidden();
  await page.setViewportSize({ width: 375, height: 700 });
  await expect(page.getByRole('link', { name: 'Recent', exact: true })).toBeHidden();
  await page.getByRole('button', { name: 'Menu', exact: true }).click();
  await page.getByRole('link', { name: 'Recent', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Recent' })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('a profile picture is seen by colleagues and can be removed', async ({ browser }) => {
  const [anna, ben] = await Promise.all([register(browser, 'Anna'), register(browser, 'Ben')]);
  await team(anna, ben, 'Studio');
  await anna.page.getByRole('link', { name: 'Settings' }).click();
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');
  await anna.page.getByTestId('avatar-input').setInputFiles({ name: 'me.png', mimeType: 'image/png', buffer: png });
  await expect(anna.page.getByText('Your picture was changed')).toBeVisible();
  await ben.page.getByRole('listitem').filter({ hasText: 'Studio' }).getByRole('link', { name: 'Members and activity' }).click();
  const seen = ben.page.locator('main img.avatar');
  await expect(seen).toBeVisible();
  expect(await seen.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBe(256);
  await anna.page.getByRole('button', { name: 'Remove picture' }).click();
  await expect(anna.page.getByText('Your picture was removed')).toBeVisible();
  await ben.page.reload();
  await expect(ben.page.getByRole('heading', { name: 'Studio' })).toBeVisible();
  await expect(seen).toHaveCount(0);
});
