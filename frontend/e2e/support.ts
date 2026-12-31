import { expect, type Browser, type Page } from '@playwright/test';
import { randomBytes } from 'node:crypto';

export interface Person { page: Page; name: string; email: string; password: string }

export const ready = (page: Page) => expect(page.getByText('Checking…')).toHaveCount(0);

/** Every test registers its own people, so tests can run at the same time and again. */
export async function register(browser: Browser, name: string): Promise<Person> {
  const context = await browser.newContext({ permissions: ['camera', 'microphone'] });
  const page = await context.newPage();
  const username = `${name.toLowerCase()}${randomBytes(4).toString('hex')}`;
  const person = { page, name: username, email: `${username}@example.test`, password: randomBytes(12).toString('hex') };
  await page.goto('/register');
  await page.getByLabel('Your name').fill(name);
  await page.getByLabel('Username').fill(username);
  await page.getByLabel('Email').fill(person.email);
  await page.getByLabel('Password').fill(person.password);
  await page.getByRole('button', { name: 'Create account' }).click();
  await expect(page.getByRole('heading', { name: `Hello, ${name}` })).toBeVisible();
  return person;
}

export async function openDrive(page: Page) {
  await page.getByRole('link', { name: 'My Drive', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Upload files' })).toBeVisible();
}

export async function upload(page: Page, name: string, content: Buffer, mimeType = 'application/octet-stream') {
  await page.getByTestId('file-input').setInputFiles({ name, mimeType, buffer: content });
  await expect(page.getByRole('row').getByRole('link', { name })).toBeVisible();
}

export async function item(page: Page, name: string, action: string) {
  await page.getByRole('button', { name: `Actions for ${name}` }).click();
  await page.getByRole('menuitem', { name: action, exact: true }).click();
}

export async function team(owner: Person, other: Person, name: string) {
  await owner.page.getByRole('link', { name: 'Workspaces', exact: true }).click();
  await owner.page.getByRole('button', { name: 'New team workspace' }).click();
  await owner.page.getByRole('dialog').getByLabel('Name').fill(name);
  await owner.page.getByRole('button', { name: 'Create', exact: true }).click();
  await owner.page.getByRole('listitem').filter({ hasText: name }).getByRole('link', { name: 'Members and activity' }).click();
  await owner.page.getByLabel('Email').fill(other.email);
  await owner.page.getByRole('button', { name: 'Send invitation' }).click();
  await expect(owner.page.getByText('Invitation sent')).toBeVisible();
  await other.page.getByRole('link', { name: 'Workspaces', exact: true }).click();
  await other.page.getByRole('button', { name: 'Join' }).click();
  await expect(other.page.getByRole('link', { name })).toBeVisible();
}
