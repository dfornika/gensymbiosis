import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib';
import { Construct } from 'constructs';
import * as acm from 'aws-cdk-lib/aws-certificatemanager';
import * as cloudfront from 'aws-cdk-lib/aws-cloudfront';
import * as origins from 'aws-cdk-lib/aws-cloudfront-origins';
import * as route53 from 'aws-cdk-lib/aws-route53';
import * as targets from 'aws-cdk-lib/aws-route53-targets';
import * as s3 from 'aws-cdk-lib/aws-s3';
import * as s3deploy from 'aws-cdk-lib/aws-s3-deployment';

export interface PlaceholderStackProps extends cdk.StackProps {
  /** The same domain the app is served at. */
  readonly domainName: string;
  readonly hostedZoneName: string;
  readonly hostedZoneId: string;
}

/**
 * A static page at the app's domain for when the app isn't up: S3 behind
 * CloudFront, costing next to nothing. Its DNS record is the SECONDARY half
 * of a Route 53 failover pair; the app stack's record is the PRIMARY and is
 * healthy only while the load balancer has a healthy task. So people get the
 * app when it's up, and this page when it's down, being deployed, or
 * destroyed, with nothing to switch by hand.
 *
 * Must be deployed in us-east-1: CloudFront only takes certificates from there.
 */
export class PlaceholderStack extends cdk.Stack {
  constructor(scope: Construct, id: string, props: PlaceholderStackProps) {
    super(scope, id, props);

    const zone = route53.HostedZone.fromHostedZoneAttributes(this, 'Zone', {
      zoneName: props.hostedZoneName,
      hostedZoneId: props.hostedZoneId,
    });
    const certificate = new acm.Certificate(this, 'Certificate', {
      domainName: props.domainName,
      validation: acm.CertificateValidation.fromDns(zone),
    });

    // Private bucket; only the distribution can read it.
    const bucket = new s3.Bucket(this, 'Site', {
      blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL,
      encryption: s3.BucketEncryption.S3_MANAGED,
      enforceSSL: true,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
      autoDeleteObjects: true,
    });

    // Any other path (/ui/, /api/..., /health) gets the page with a 503, so
    // nothing mistakes the placeholder for the app being up.
    const page = (httpStatus: number): cloudfront.ErrorResponse => ({
      httpStatus,
      responsePagePath: '/index.html',
      responseHttpStatus: 503,
      ttl: cdk.Duration.minutes(1),
    });
    const distribution = new cloudfront.Distribution(this, 'Distribution', {
      comment: `gensymbiosis placeholder for ${props.domainName}`,
      defaultBehavior: {
        origin: origins.S3BucketOrigin.withOriginAccessControl(bucket),
        viewerProtocolPolicy: cloudfront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
        cachePolicy: cloudfront.CachePolicy.CACHING_OPTIMIZED,
      },
      defaultRootObject: 'index.html',
      domainNames: [props.domainName],
      certificate,
      priceClass: cloudfront.PriceClass.PRICE_CLASS_100,
      httpVersion: cloudfront.HttpVersion.HTTP2_AND_3,
      // The app's load balancer has no IPv6 (no AAAA record), so neither does
      // this: an AAAA record here would send IPv6 clients to the placeholder
      // even while the app is up.
      enableIpv6: false,
      // A missing key from a private bucket comes back as 403.
      errorResponses: [
        page(403),
        page(404),
      ],
    });

    new s3deploy.BucketDeployment(this, 'Deploy', {
      sources: [s3deploy.Source.asset(path.join(__dirname, '..', 'placeholder'))],
      destinationBucket: bucket,
      distribution,
      distributionPaths: ['/*'],
    });

    // The L1 record, because CDK's ARecord insists that failover aliases set
    // EvaluateTargetHealth, which Route 53 refuses for CloudFront targets. A
    // secondary has nothing to fail over to anyway.
    new route53.CfnRecordSet(this, 'AliasRecord', {
      hostedZoneId: zone.hostedZoneId,
      name: `${props.domainName}.`,
      type: 'A',
      failover: 'SECONDARY',
      setIdentifier: 'placeholder',
      aliasTarget: {
        dnsName: distribution.distributionDomainName,
        hostedZoneId: targets.CloudFrontTarget.getHostedZoneId(this),
        evaluateTargetHealth: false,
      },
    });

    new cdk.CfnOutput(this, 'DistributionDomainName', { value: distribution.distributionDomainName });
  }
}
