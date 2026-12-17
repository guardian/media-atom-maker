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

	void test('exposes only asset publish and update webhooks', () => {
		const app = new App();
		const stack = new IconikWebhookIngestion(app, 'IconikWebhookIngestion', {
			stack: 'media-service',
			stage: 'TEST',
		});
		const template = Template.fromStack(stack);
		template.resourceCountIs('AWS::ApiGateway::Method', 2);
		template.resourceCountIs('AWS::ApiGateway::Resource', 3);
		template.hasResourceProperties('AWS::ApiGateway::Resource', {
			PathPart: 'asset',
		});
		template.hasResourceProperties('AWS::ApiGateway::Resource', {
			PathPart: 'publish',
		});
		template.hasResourceProperties('AWS::ApiGateway::Resource', {
			PathPart: 'update',
		});
		template.hasOutput('AssetPublishWebhookUrl', {});
		template.hasOutput('AssetUpdateWebhookUrl', {});
	});
});
