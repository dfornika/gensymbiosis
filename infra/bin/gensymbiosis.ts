#!/usr/bin/env node
import * as cdk from 'aws-cdk-lib';
import { GensymbiosisStack } from '../lib/gensymbiosis-stack';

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

// Deploys to whichever account and region your AWS credentials and profile
// point at (CDK_DEFAULT_ACCOUNT and CDK_DEFAULT_REGION, set by the cdk CLI).
new GensymbiosisStack(app, 'Gensymbiosis', {
  env: { account: process.env.CDK_DEFAULT_ACCOUNT, region: process.env.CDK_DEFAULT_REGION },
  description: `gensymbiosis on Fargate behind an ALB at https://${domainName}`,
  domainName,
  hostedZoneName: setting('hostedZoneName')!,
  hostedZoneId: setting('hostedZoneId')!,
  googleClientId: setting('googleClientId')!,
  adminEmails: setting('adminEmails')!,
  allowedEmails: setting('allowedEmails', false),
});
