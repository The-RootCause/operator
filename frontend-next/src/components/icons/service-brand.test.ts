import { describe, expect, test } from 'bun:test';
import { BRAND_KEYS, hasBrandLogo } from './brands';
import { SERVICE_BRAND_KEYS, parseHost, serviceFromName, serviceFromUrl } from './service-brand';

describe('serviceFromUrl', () => {
  const cases: Array<[string, string | null]> = [
    ['https://api.stripe.com/v1/charges', 'STRIPE'],
    ['https://hooks.slack.com/services/T000/B000/XXX', 'SLACK'],
    ['https://slack.com/api/chat.postMessage', 'SLACK'],
    ['https://api.github.com/repos/o/r/issues', 'GITHUB'],
    ['https://raw.githubusercontent.com/o/r/main/README.md', 'GITHUB'],
    ['https://gitlab.com/api/v4/projects', 'GITLAB'],
    ['https://api.notion.com/v1/pages', 'NOTION'],
    ['https://acme.atlassian.net/rest/api/3/issue', 'JIRA'],
    ['https://acme.atlassian.net/wiki/spaces/ENG', 'CONFLUENCE'],
    ['https://api.linear.app/graphql', 'LINEAR'],
    ['https://acme.my.salesforce.com/services/data/v60.0', 'SALESFORCE'],
    ['https://api.hubapi.com/crm/v3/objects/contacts', 'HUBSPOT'],
    ['https://acme.zendesk.com/api/v2/tickets.json', 'ZENDESK'],
    ['https://api.intercom.io/conversations', 'INTERCOM'],
    ['https://acme.myshopify.com/admin/api/2024-10/orders.json', 'SHOPIFY'],
    ['https://api.twilio.com/2010-04-01/Accounts', 'TWILIO'],
    ['https://sheets.googleapis.com/v4/spreadsheets/abc', 'GOOGLE_SHEETS'],
    ['https://www.googleapis.com/calendar/v3/calendars', 'GOOGLE_CALENDAR'],
    ['https://www.googleapis.com/drive/v3/files', 'GOOGLE_DRIVE'],
    ['https://gmail.googleapis.com/gmail/v1/users/me', 'GMAIL'],
    ['https://maps.googleapis.com/maps/api/geocode/json', 'GOOGLE'],
    ['https://docs.google.com/spreadsheets/d/abc', 'GOOGLE_SHEETS'],
    ['https://firestore.googleapis.com/v1/projects/x', 'FIREBASE'],
    ['https://graph.microsoft.com/v1.0/me', 'MICROSOFT'],
    ['https://s3.eu-west-1.amazonaws.com/bucket', 'AWS'],
    ['https://bedrock-runtime.us-east-1.amazonaws.com/model', 'BEDROCK'],
    ['https://api.airtable.com/v0/app', 'AIRTABLE'],
    ['https://app.asana.com/api/1.0/tasks', 'ASANA'],
    ['https://api.trello.com/1/cards', 'TRELLO'],
    ['https://discord.com/api/webhooks/1/x', 'DISCORD'],
    ['https://api.telegram.org/bot123/sendMessage', 'TELEGRAM'],
    ['https://us21.api.mailchimp.com/3.0/lists', 'MAILCHIMP'],
    ['https://api-m.paypal.com/v2/checkout/orders', 'PAYPAL'],
    ['https://api.calendly.com/scheduled_events', 'CALENDLY'],
    ['https://api.zoom.us/v2/users', 'ZOOM'],
    ['https://api.dropboxapi.com/2/files/list_folder', 'DROPBOX'],
    ['https://api.box.com/2.0/files', 'BOX'],
    ['https://api.figma.com/v1/files/x', 'FIGMA'],
    ['https://sentry.io/api/0/projects/', 'SENTRY'],
    ['https://api.pagerduty.com/incidents', 'PAGERDUTY'],
    ['https://api.datadoghq.eu/api/v1/events', 'DATADOG'],
    ['https://api.vercel.com/v6/deployments', 'VERCEL'],
    ['https://abc.supabase.co/rest/v1/table', 'SUPABASE'],
    ['https://api.openai.com/v1/chat/completions', 'OPENAI'],
    ['https://hooks.zapier.com/hooks/catch/1/2', 'ZAPIER'],
    ['https://user:pass@api.stripe.com:443/v1', 'STRIPE'],
    ['api.stripe.com/v1/charges', 'STRIPE'],
    // Look-alikes and unknowns
    ['https://notstripe.com/v1', null],
    ['https://stripe.com.evil.example/v1', null],
    ['https://api.openweathermap.org/data/2.5/weather', null],
    ['https://api.sendgrid.com/v3/mail/send', null],
    ['https://example.com/hooks/followup', null],
    ['{{vars.BASE_URL}}/orders', null],
    ['https://{{host}}/x', null],
    ['', null]
  ];
  for (const [url, brand] of cases) {
    test(`${url || '(empty)'} → ${brand}`, () => expect(serviceFromUrl(url)).toBe(brand as never));
  }

  test('parseHost strips credentials and port', () => {
    expect(parseHost('https://u:p@Example.COM:8443/a/b?x=1')).toEqual({
      host: 'example.com',
      path: '/a/b'
    });
  });
});

describe('serviceFromName', () => {
  const cases: Array<[string, string | null]> = [
    ['OPENAI_API_KEY', 'OPENAI'],
    ['secrets.STRIPE_SECRET_KEY', 'STRIPE'],
    ['slack-bot-token', 'SLACK'],
    ['GITHUB_TOKEN', 'GITHUB'],
    ['AWS_ACCESS_KEY_ID', 'AWS'],
    ['MAKE_TIMEOUT', null],
    ['DATABASE_URL', null],
    ['STRIPEY', null]
  ];
  for (const [name, brand] of cases) {
    test(`${name} → ${brand}`, () => expect(serviceFromName(name)).toBe(brand as never));
  }
});

describe('service coverage', () => {
  test('every brand the matchers return renders a real logo', () => {
    for (const key of SERVICE_BRAND_KEYS) {
      expect(BRAND_KEYS).toContain(key);
      expect(`${key}:${hasBrandLogo(key)}`).toBe(`${key}:true`);
    }
  });
});
