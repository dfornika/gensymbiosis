#!/usr/bin/env node
import * as cdk from 'aws-cdk-lib';
import { GensymbiosisStack } from '../lib/gensymbiosis-stack';
import { PlaceholderStack } from '../lib/placeholder-stack';

const app = new cdk.App();

// A setting from `-c name=value` on the command line or from the context in
// cdk.context.json, which is gitignored: these describe one deployment, not
// the app. See README.md.
function setting(name: string, required = true): string | undefined {
  const value = app.node.tryGetContext(name);
  if (required && (value === undefined || value === '')) {
    throw new Error(`Missing setting "${name}": add it to cdk.context.json or pass -c ${name}=...`);
  }
  return value === undefined || value === '' ? undefined : String(value);
}

const domainName = setting('domainName')!;
const hostedZoneName = setting('hostedZoneName')!;
const hostedZoneId = setting('hostedZoneId')!;

// Deploys to whichever account and region your AWS credentials and profile
// point at (CDK_DEFAULT_ACCOUNT and CDK_DEFAULT_REGION, set by the cdk CLI).
new GensymbiosisStack(app, 'Gensymbiosis', {
  env: { account: process.env.CDK_DEFAULT_ACCOUNT, region: process.env.CDK_DEFAULT_REGION },
  description: `gensymbiosis on Fargate behind an ALB at https://${domainName}`,
  domainName,
  hostedZoneName,
  hostedZoneId,
  googleClientId: setting('googleClientId')!,
  adminEmails: setting('adminEmails')!,
  allowedEmails: setting('allowedEmails', false),
  dataFileSystemId: setting('dataFileSystemId', false),
  agents: setting('agents', false) !== 'false',
});

// The cheap static page shown at the same domain while the app is down. It
// stays up when the app stack is destroyed. CloudFront only takes certificates
// from us-east-1, so it lives there whatever region the app is in.
new PlaceholderStack(app, 'GensymbiosisPlaceholder', {
  env: { account: process.env.CDK_DEFAULT_ACCOUNT, region: 'us-east-1' },
  description: `Static placeholder page for https://${domainName} while gensymbiosis is down`,
  domainName,
  hostedZoneName,
  hostedZoneId,
});
