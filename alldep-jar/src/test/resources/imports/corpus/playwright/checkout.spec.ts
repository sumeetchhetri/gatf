/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
// Δ189 corpus: page objects and fixtures defined in the spec itself (sanitised; *.example.test hosts).
import { test as base, expect, type Page, type Locator } from '@playwright/test';

class LoginPage {
  readonly page: Page;
  readonly user: Locator;
  readonly password: Locator;
  readonly submit: Locator;

  constructor(page: Page) {
    this.page = page;
    this.user = page.getByLabel('Email address');
    this.password = page.locator('#password');
    this.submit = page.getByRole('button', { name: 'Sign in' });
  }

  async open() {
    await this.page.goto('/login');
  }

  async login(email: string, secret: string) {
    await this.user.fill(email);
    await this.password.fill(secret);
    await this.submit.click();
  }
}

class CartPage {
  constructor(private readonly page: Page) {}

  get badge() {
    return this.page.getByTestId('cart-count');
  }

  async add(sku: string) {
    await this.page.locator(`[data-sku="${sku}"] button.add`).click();
  }
}

type Fixtures = { loginPage: LoginPage; cart: CartPage; locale: string };

const test = base.extend<Fixtures>({
  locale: ['en-IN', { option: true }],
  loginPage: async ({ page }, use) => {
    const lp = new LoginPage(page);
    await lp.open();
    await use(lp);
  },
  cart: async ({ page }, use) => {
    await use(new CartPage(page));
    await page.goto('/logout');
  },
});

test.use({ baseURL: 'https://shop.example.test' });

const BUYER = 'ada@example.test';

test.describe('checkout', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('buyer signs in', async ({ loginPage, page }) => {
    await loginPage.login(BUYER, 'corpus-pw-QQQQ7777');
    await expect(page).toHaveURL('https://shop.example.test/account');
    await expect(page.getByRole('heading', { name: 'My account', level: 1 })).toBeVisible();
    await expect(page.getByText('Welcome back, Ada', { exact: true })).toBeVisible();
  });

  test('adds two items', async ({ page, cart }) => {
    const search = page.getByPlaceholder('Search products');
    await search.fill('socks');
    await search.press('Enter');
    await cart.add('SKU-7');
    await cart.add('SKU-9');
    await expect(cart.badge).toHaveText('2');
    await expect(page.locator('.toast')).toContainText('added');
    await page
      .locator('select#size')
      .selectOption({ label: 'Large' });
    await expect(page.locator('#qty')).toHaveValue('1');
    await expect(page.locator('#gift')).not.toBeChecked();
  });

  test.skip('legacy coupon flow', async ({ page }) => {
    await page.getByRole('link', { name: 'Coupons' }).click();
    await expect(page.getByAltText('Coupon banner')).toBeVisible();
  });

  test('pays with a card', async ({ page }) => {
    await page.getByRole('button', { name: /pay now/i }).click();
    await page.frameLocator('#card-frame').locator('input[name=number]').fill('4242424242424242');
    await page.keyboard.press('Tab');
    for (const i of [1, 2, 3]) {
      await page.locator('.next').click();
    }
    await expect(page.locator('.receipt')).toHaveScreenshot();
    await expect(page.locator('ul.lines > li')).toHaveCount(3);
    await page.locator('ul.lines > li').nth(1).hover();
    await expect.soft(page.locator('#total')).toHaveText('₹ 1,200.00');
  });
});
