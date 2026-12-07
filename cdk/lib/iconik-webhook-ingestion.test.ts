import { suite, test } from 'node:test';
import { App } from 'aws-cdk-lib';
import { Template } from 'aws-cdk-lib/assertions';
import { IconikWebhookIngestion } from './iconik-webhook-ingestion';

void suite('The IconikWebhookIngestion stack', () => {
	void test('matches the snapshot', (t) => {
		const app = new App();
		const stack = new IconikWebhookIngestion(app, 'IconikWebhookIngestion', {
			stack: 'media-service',
			stage: 'TEST',
		});
		const template = Template.fromStack(stack);
		t.assert.snapshot(template.toJSON());
	});
});
