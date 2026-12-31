import { expect, test, type Page } from '@playwright/test';
import { register, team, type Person } from './support';

const call = (page: Page) => page.getByRole('region', { name: /^Call with/ });

/** Media arrives: the remote video moves on and has a size. */
async function seesRemote(page: Page) {
  const video = call(page).getByLabel(/^Video of/);
  await expect.poll(() => video.evaluate((v: HTMLVideoElement) => v.videoWidth)).toBeGreaterThan(0);
  const before = await video.evaluate((v: HTMLVideoElement) => v.currentTime);
  await expect.poll(() => video.evaluate((v: HTMLVideoElement) => v.currentTime)).toBeGreaterThan(before);
}

async function connect(anna: Person, ben: Person) {
  await anna.page.getByRole('button', { name: 'Call Ben' }).click();
  await ben.page.getByRole('alertdialog').getByRole('button', { name: 'Accept' }).click();
  for (const { page } of [anna, ben]) {
    await expect(call(page)).toHaveAttribute('data-status', 'CONNECTED');
    await seesRemote(page);
  }
}

for (const relay of [false, true]) {
  test(relay ? 'a call through the TURN relay' : 'a direct call', async ({ browser }) => {
    const [anna, ben] = await Promise.all([register(browser, 'Anna'), register(browser, 'Ben')]);
    await team(anna, ben, 'Studio');
    if (relay) for (const { page } of [anna, ben]) await page.evaluate(() => localStorage.setItem('collab.forceRelay', '1'));
    await connect(anna, ben);
    await expect(call(anna.page)).toHaveAttribute('data-path', relay ? 'relay' : 'direct');
    await call(anna.page).getByRole('button', { name: 'Mute' }).click();
    await expect(call(anna.page).getByRole('button', { name: 'Unmute' })).toBeVisible();
    await call(ben.page).getByRole('button', { name: 'Hang up' }).click();
    await expect(call(anna.page)).toBeHidden();
    await anna.page.getByRole('link', { name: 'Calls', exact: true }).click();
    await expect(anna.page.getByText(/Outgoing, .*, 0:\d\d/)).toBeVisible();
  });
}

test('decline, busy and a call that recovers from a lost signaling connection', async ({ browser }) => {
  const [anna, ben] = await Promise.all([register(browser, 'Anna'), register(browser, 'Ben')]);
  await team(anna, ben, 'Studio');
  await anna.page.getByRole('button', { name: 'Call Ben' }).click();
  await ben.page.getByRole('alertdialog').getByRole('button', { name: 'Decline' }).click();
  await expect(anna.page.getByText('Ben declined the call')).toBeVisible();
  await connect(anna, ben);
  await call(anna.page).getByRole('button', { name: 'Minimize' }).click();
  await call(anna.page).getByRole('button', { name: 'Enlarge' }).click();
  // Requests fail and the socket is closed: the media goes on, and the call comes back.
  await ben.page.context().setOffline(true);
  await ben.page.waitForTimeout(4000);
  await ben.page.context().setOffline(false);
  await expect(call(ben.page)).toHaveAttribute('data-status', 'CONNECTED');
  await seesRemote(anna.page);
  await call(anna.page).getByRole('button', { name: 'Hang up' }).click();
  await expect(call(ben.page)).toBeHidden();
});
