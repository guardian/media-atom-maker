import 'source-map-support/register';
import { GuRoot } from '@guardian/cdk/lib/constructs/root';
import { IconikWebhookIngestion } from '../lib/iconik-webhook-ingestion';

const app = new GuRoot();
new IconikWebhookIngestion(app, 'IconikWebhookIngestion-euwest-1-CODE', {
	stack: 'media-service',
	stage: 'CODE',
	env: { region: 'eu-west-1' },
});
new IconikWebhookIngestion(app, 'IconikWebhookIngestion-euwest-1-PROD', {
	stack: 'media-service',
	stage: 'PROD',
	env: { region: 'eu-west-1' },
});
