import type { GuStackProps } from '@guardian/cdk/lib/constructs/core';
import { GuStack } from '@guardian/cdk/lib/constructs/core';
import { GuLambdaFunction } from '@guardian/cdk/lib/constructs/lambda';
import type { App } from 'aws-cdk-lib';
import { Aws, CfnOutput, Duration, Tags } from 'aws-cdk-lib';
import {
	ApiKeySourceType,
	AwsIntegration,
	EndpointType,
	PassthroughBehavior,
	RestApi,
} from 'aws-cdk-lib/aws-apigateway';
import {
	Alarm,
	ComparisonOperator,
	TreatMissingData,
} from 'aws-cdk-lib/aws-cloudwatch';
import { SnsAction } from 'aws-cdk-lib/aws-cloudwatch-actions';
import { PolicyStatement, Role, ServicePrincipal } from 'aws-cdk-lib/aws-iam';
import { Runtime } from 'aws-cdk-lib/aws-lambda';
import { SqsEventSource } from 'aws-cdk-lib/aws-lambda-event-sources';
import { Topic } from 'aws-cdk-lib/aws-sns';
import { Queue, QueueEncryption } from 'aws-cdk-lib/aws-sqs';

const app = 'iconik-webhook-ingestion';

const lambdaTimeout = Duration.seconds(30);

// Media Atom Maker lambda artifacts live in this bucket (see conf/riff-raff.yaml)
const artifactBucketSsmPath = '/media-atom-maker/artifact.bucket';

export class IconikWebhookIngestion extends GuStack {
	constructor(scope: App, id: string, props: GuStackProps) {
		super(scope, id, props);

		const { stage } = props;

		Tags.of(this).add('App', app);

		const deadLetterQueue = new Queue(this, 'DeadLetterQueue', {
			queueName: `${app}-dlq-${stage}`,
			retentionPeriod: Duration.days(14),
			encryption: QueueEncryption.SQS_MANAGED,
			enforceSSL: true,
		});

		const queue = new Queue(this, 'Queue', {
			queueName: `${app}-${stage}`,
			// AWS recommends at least 6x the consuming lambda's timeout
			visibilityTimeout: Duration.seconds(lambdaTimeout.toSeconds() * 6),
			encryption: QueueEncryption.SQS_MANAGED,
			enforceSSL: true,
			deadLetterQueue: { queue: deadLetterQueue, maxReceiveCount: 5 },
		});

		const apiGatewaySqsRole = new Role(this, 'ApiGatewaySqsRole', {
			assumedBy: new ServicePrincipal('apigateway.amazonaws.com'),
		});
		queue.grantSendMessages(apiGatewaySqsRole);

		// webhookType is sent as an SQS message attribute so the lambda can route each message to the right MAM endpoint
		const sqsIntegration = (webhookType: string) =>
			new AwsIntegration({
				service: 'sqs',
				path: `${Aws.ACCOUNT_ID}/${queue.queueName}`,
				integrationHttpMethod: 'POST',
				options: {
					credentialsRole: apiGatewaySqsRole,
					// reject content types without a request template rather than forwarding them unmodified to SQS
					passthroughBehavior: PassthroughBehavior.NEVER,
					requestParameters: {
						'integration.request.header.Content-Type':
							"'application/x-www-form-urlencoded'",
					},
					requestTemplates: {
						'application/json': [
							'Action=SendMessage',
							'MessageBody=$util.urlEncode($input.body)',
							'MessageAttribute.1.Name=apiGatewayRequestId',
							'MessageAttribute.1.Value.DataType=String',
							'MessageAttribute.1.Value.StringValue=$util.urlEncode($context.requestId)',
							'MessageAttribute.2.Name=webhookType',
							'MessageAttribute.2.Value.DataType=String',
							`MessageAttribute.2.Value.StringValue=${encodeURIComponent(webhookType)}`,
						].join('&'),
					},
					integrationResponses: [
						{
							statusCode: '200',
							responseTemplates: {
								'application/json': '{"requestId":"$context.requestId"}',
							},
						},
						{
							statusCode: '500',
							selectionPattern: '[45]\\d{2}',
							responseTemplates: {
								'application/json': '{"error":"Failed to enqueue webhook"}',
							},
						},
					],
				},
			});

		const api = new RestApi(this, 'Api', {
			restApiName: `${app}-${stage}`,
			description:
				'Receives Iconik webhooks and enqueues them to SQS for media-atom-maker',
			endpointTypes: [EndpointType.REGIONAL],
			apiKeySourceType: ApiKeySourceType.HEADER,
			cloudWatchRole: false,
			deployOptions: {
				stageName: stage,
				throttlingRateLimit: 50,
				throttlingBurstLimit: 100,
			},
		});

		const methodOptions = {
			apiKeyRequired: true,
			methodResponses: [{ statusCode: '200' }, { statusCode: '500' }],
		};

		api.root
			.addResource('webhook')
			.addMethod('POST', sqsIntegration('test'), methodOptions);

		const asset = api.root.addResource('asset');
		asset
			.addResource('create')
			.addMethod('POST', sqsIntegration('asset/create'), methodOptions);
		asset
			.addResource('publish')
			.addMethod('POST', sqsIntegration('asset/publish'), methodOptions);
		asset
			.addResource('update')
			.addMethod('POST', sqsIntegration('asset/update'), methodOptions);

		api.root
			.addResource('file')
			.addResource('update')
			.addMethod('POST', sqsIntegration('file/update'), methodOptions);

		const apiKey = api.addApiKey('ApiKey', {
			apiKeyName: `${app}-${stage}`,
			description: 'Sent by Iconik in the x-api-key header of webhook requests',
		});

		api
			.addUsagePlan('UsagePlan', {
				name: `${app}-${stage}`,
				throttle: { rateLimit: 50, burstLimit: 100 },
				apiStages: [{ api, stage: api.deploymentStage }],
			})
			.addApiKey(apiKey);

		const lambda = new GuLambdaFunction(this, 'Lambda', {
			app,
			functionName: `${app}-${stage}`,
			fileName: `${app}.zip`,
			bucketNamePath: artifactBucketSsmPath,
			handler: 'index.handler',
			runtime: Runtime.NODEJS_22_X,
			timeout: lambdaTimeout,
		});

		lambda.addEventSource(
			new SqsEventSource(queue, {
				batchSize: 10,
				reportBatchItemFailures: true,
				// limit concurrent requests to media-atom-maker
				maxConcurrency: 5,
			}),
		);

		lambda.addToRolePolicy(
			new PolicyStatement({
				actions: ['secretsmanager:GetSecretValue'],
				resources: ['hostname', 'hmac-secret'].map(
					(name) =>
						`arn:aws:secretsmanager:${Aws.REGION}:${Aws.ACCOUNT_ID}:secret:media-service/${stage}/media-atom-maker/${name}-*`,
				),
			}),
		);

		const alertTopic = new Topic(this, 'AlertTopic', {
			displayName: `${app} alerts (${stage})`,
		});

		new Alarm(this, 'DeadLetterQueueAlarm', {
			alarmName: `${app}-dlq-not-empty-${stage}`,
			alarmDescription: `Iconik webhooks failed to be delivered to media-atom-maker and are in ${deadLetterQueue.queueName}`,
			metric: deadLetterQueue.metricApproximateNumberOfMessagesVisible({
				period: Duration.minutes(5),
				statistic: 'Maximum',
			}),
			threshold: 1,
			comparisonOperator: ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
			evaluationPeriods: 1,
			treatMissingData: TreatMissingData.NOT_BREACHING,
			actionsEnabled: stage === 'PROD',
		}).addAlarmAction(new SnsAction(alertTopic));

		new CfnOutput(this, 'WebhookUrl', {
			value: api.urlForPath('/webhook'),
			description: 'URL to configure as the Iconik test webhook target',
		});

		new CfnOutput(this, 'AssetCreateWebhookUrl', {
			value: api.urlForPath('/asset/create'),
			description: 'URL to configure as the Iconik asset create webhook target',
		});

		new CfnOutput(this, 'AssetPublishWebhookUrl', {
			value: api.urlForPath('/asset/publish'),
			description:
				'URL to configure as the Iconik asset publish webhook target',
		});

		new CfnOutput(this, 'AssetUpdateWebhookUrl', {
			value: api.urlForPath('/asset/update'),
			description:
				'URL to configure as the Iconik asset metadata update webhook target',
		});

		new CfnOutput(this, 'FileUpdateWebhookUrl', {
			value: api.urlForPath('/file/update'),
			description:
				'URL to configure as the Iconik file create/update webhook target',
		});

		new CfnOutput(this, 'ApiKeyId', {
			value: apiKey.keyId,
			description:
				'Retrieve the value with: aws apigateway get-api-key --include-value --api-key <id>',
		});
	}
}
