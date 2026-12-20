import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib';
import { Construct } from 'constructs';
import * as acm from 'aws-cdk-lib/aws-certificatemanager';
import * as cloudwatch from 'aws-cdk-lib/aws-cloudwatch';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as efs from 'aws-cdk-lib/aws-efs';
import * as elbv2 from 'aws-cdk-lib/aws-elasticloadbalancingv2';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as route53 from 'aws-cdk-lib/aws-route53';
import * as targets from 'aws-cdk-lib/aws-route53-targets';
import * as secretsmanager from 'aws-cdk-lib/aws-secretsmanager';
import { Platform } from 'aws-cdk-lib/aws-ecr-assets';

export interface GensymbiosisStackProps extends cdk.StackProps {
  /** Where the app is served, e.g. gensymbiosis.dfornika.net. */
  readonly domainName: string;
  /** The existing public Route 53 hosted zone the domain lives in. */
  readonly hostedZoneName: string;
  readonly hostedZoneId: string;
  /** GOOGLE_CLIENT_ID: not secret, it appears in the sign-in redirect. */
  readonly googleClientId: string;
  /** GENSYMBIOSIS_ADMIN_EMAILS */
  readonly adminEmails: string;
  /** GENSYMBIOSIS_ALLOWED_EMAILS, optional. */
  readonly allowedEmails?: string;
  /**
   * The server's own agents (gensymbiosis.agents): GENSYMBIOSIS_AGENTS, and
   * the task's permission to call models on Bedrock. On unless the setting
   * `agents` is "false". Each agent still starts off until an admin turns it
   * on at /auth/agents.
   */
  readonly agents?: boolean;
  /**
   * An EFS file system kept from an earlier deploy (fs-...), to use for /data
   * instead of making a new one. Optional.
   */
  readonly dataFileSystemId?: string;
}

/** The uid the image runs as (see the Dockerfile). */
const APP_UID = '10001';
const APP_PORT = 8080;

export class GensymbiosisStack extends cdk.Stack {
  constructor(scope: Construct, id: string, props: GensymbiosisStackProps) {
    super(scope, id, props);

    // Network: two public subnets and no NAT gateway. The task gets a public
    // IP so it can reach ECR, Secrets Manager, CloudWatch Logs and Google;
    // its security group only lets the load balancer in.
    const vpc = new ec2.Vpc(this, 'Vpc', {
      maxAzs: 2,
      natGateways: 0,
      subnetConfiguration: [{ name: 'public', subnetType: ec2.SubnetType.PUBLIC, cidrMask: 24 }],
    });

    // DNS and the certificate.
    const zone = route53.HostedZone.fromHostedZoneAttributes(this, 'Zone', {
      zoneName: props.hostedZoneName,
      hostedZoneId: props.hostedZoneId,
    });
    const certificate = new acm.Certificate(this, 'Certificate', {
      domainName: props.domainName,
      validation: acm.CertificateValidation.fromDns(zone),
    });

    // Secrets. CloudFormation fills each with a random placeholder so the
    // task can start; replace the Google one with the real value yourself (see
    // infra/README.md). Nothing secret is in this code or the template. Their
    // names are generated, so a later deploy never collides with secrets left
    // over from an earlier one, and they go when the stack goes.
    const googleClientSecret = new secretsmanager.Secret(this, 'GoogleClientSecret', {
      description: 'GOOGLE_CLIENT_SECRET for gensymbiosis. Replace the placeholder with the OAuth client secret.',
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });
    const sessionSecret = new secretsmanager.Secret(this, 'SessionSecret', {
      description: 'GENSYMBIOSIS_SESSION_SECRET for gensymbiosis, 32 or more random characters, kept the same across restarts.',
      generateSecretString: { passwordLength: 48, excludePunctuation: true },
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });

    // Storage at /data for the accounts file, owned by the app's uid through
    // an access point. Kept if the stack is deleted, so the list of who has
    // been let in survives; delete it by hand when you no longer want it.
    //
    // With dataFileSystemId set, the stack uses that kept file system instead
    // of making one: it adds mount targets in this VPC, a security group and
    // an access point (all deleted with the stack), and leaves the file
    // system itself alone.
    const accessPointOptions: efs.AccessPointOptions = {
      path: '/gensymbiosis',
      posixUser: { uid: APP_UID, gid: APP_UID },
      createAcl: { ownerUid: APP_UID, ownerGid: APP_UID, permissions: '750' },
    };
    let fileSystem: efs.IFileSystem;
    let accessPoint: efs.IAccessPoint;
    const mountTargets: Construct[] = [];
    if (props.dataFileSystemId) {
      const securityGroup = new ec2.SecurityGroup(this, 'DataSecurityGroup', {
        vpc,
        description: 'NFS to the kept gensymbiosis file system',
      });
      fileSystem = efs.FileSystem.fromFileSystemAttributes(this, 'ExistingData', {
        fileSystemId: props.dataFileSystemId,
        securityGroup,
      });
      vpc.selectSubnets({ subnetType: ec2.SubnetType.PUBLIC }).subnets.forEach((subnet, i) => {
        mountTargets.push(new efs.CfnMountTarget(this, `DataMountTarget${i + 1}`, {
          fileSystemId: props.dataFileSystemId!,
          subnetId: subnet.subnetId,
          securityGroups: [securityGroup.securityGroupId],
        }));
      });
      accessPoint = new efs.AccessPoint(this, 'DataAccessPoint', { fileSystem, ...accessPointOptions });
    } else {
      const created = new efs.FileSystem(this, 'Data', {
        vpc,
        vpcSubnets: { subnetType: ec2.SubnetType.PUBLIC },
        encrypted: true,
        // Only IAM-authorized clients (the task role) can mount it.
        allowAnonymousAccess: false,
        performanceMode: efs.PerformanceMode.GENERAL_PURPOSE,
        throughputMode: efs.ThroughputMode.BURSTING,
        removalPolicy: cdk.RemovalPolicy.RETAIN,
      });
      fileSystem = created;
      accessPoint = created.addAccessPoint('AppData', accessPointOptions);
    }

    // The service.
    const cluster = new ecs.Cluster(this, 'Cluster', { vpc });

    const logGroup = new logs.LogGroup(this, 'Logs', {
      retention: logs.RetentionDays.ONE_WEEK,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });

    // One vCPU: the worlds take about a quarter of it, which leaves room for
    // an agent's cells dish to run at a clock's pace while people watch.
    const taskDefinition = new ecs.FargateTaskDefinition(this, 'Task', {
      cpu: 1024,
      memoryLimitMiB: 2048,
      runtimePlatform: {
        cpuArchitecture: ecs.CpuArchitecture.X86_64,
        operatingSystemFamily: ecs.OperatingSystemFamily.LINUX,
      },
      volumes: [{
        name: 'data',
        efsVolumeConfiguration: {
          fileSystemId: fileSystem.fileSystemId,
          transitEncryption: 'ENABLED',
          authorizationConfig: { accessPointId: accessPoint.accessPointId, iam: 'ENABLED' },
        },
      }],
    });
    fileSystem.grantReadWrite(taskDefinition.taskRole);

    // The image is built from the repo's Dockerfile and pushed to the CDK
    // bootstrap ECR repository on deploy.
    const image = ecs.ContainerImage.fromAsset(path.join(__dirname, '..', '..'), {
      platform: Platform.LINUX_AMD64,
      exclude: ['infra', '.portal', 'config.edn', '*secret*', '.git', '.github', '.claude', '.mcp.json', '.lsp', '.clj-kondo', 'site', '**/node_modules', '**/target', '**/.cpcache', '**/.shadow-cljs'],
    });

    const environment: Record<string, string> = {
      GENSYMBIOSIS_PUBLIC: 'true',
      GENSYMBIOSIS_BASE_URL: `https://${props.domainName}`,
      GOOGLE_CLIENT_ID: props.googleClientId,
      GENSYMBIOSIS_ADMIN_EMAILS: props.adminEmails,
    };
    if (props.allowedEmails) {
      environment.GENSYMBIOSIS_ALLOWED_EMAILS = props.allowedEmails;
    }
    const agents = props.agents !== false;
    environment.GENSYMBIOSIS_AGENTS = agents ? 'true' : 'false';
    if (agents) {
      // Claude and Nova through inference profiles. A profile may route a call
      // to any region it covers, so the models themselves are allowed in any
      // region; the profiles only here.
      taskDefinition.taskRole.addToPrincipalPolicy(new iam.PolicyStatement({
        actions: ['bedrock:InvokeModel', 'bedrock:InvokeModelWithResponseStream'],
        resources: [
          `arn:aws:bedrock:${this.region}:${this.account}:inference-profile/*.anthropic.claude-*`,
          `arn:aws:bedrock:${this.region}:${this.account}:inference-profile/*.amazon.nova-*`,
          'arn:aws:bedrock:*::foundation-model/anthropic.claude-*',
          'arn:aws:bedrock:*::foundation-model/amazon.nova-*',
        ],
      }));
    }

    const container = taskDefinition.addContainer('app', {
      image,
      portMappings: [{ containerPort: APP_PORT }],
      environment,
      secrets: {
        GOOGLE_CLIENT_SECRET: ecs.Secret.fromSecretsManager(googleClientSecret),
        GENSYMBIOSIS_SESSION_SECRET: ecs.Secret.fromSecretsManager(sessionSecret),
      },
      logging: ecs.LogDrivers.awsLogs({ logGroup, streamPrefix: 'app' }),
      stopTimeout: cdk.Duration.seconds(30),
    });
    container.addMountPoints({ containerPath: '/data', sourceVolume: 'data', readOnly: false });

    // Exactly one task, ever: the world lives in memory, so the old task stops
    // before the new one starts (a minute or two of downtime per deploy).
    const service = new ecs.FargateService(this, 'Service', {
      cluster,
      taskDefinition,
      desiredCount: 1,
      minHealthyPercent: 0,
      maxHealthyPercent: 100,
      assignPublicIp: true,
      vpcSubnets: { subnetType: ec2.SubnetType.PUBLIC },
      platformVersion: ecs.FargatePlatformVersion.LATEST,
      circuitBreaker: { enable: true, rollback: true },
      healthCheckGracePeriod: cdk.Duration.minutes(3),
      // ECS Exec: a shell in the running task, for thread dumps and the like
      // (see "Looking inside the running server" in docs/running.md).
      enableExecuteCommand: true,
    });
    fileSystem.connections.allowDefaultPortFrom(service);
    // The task can only mount the kept file system once its mount targets exist.
    mountTargets.forEach((mt) => service.node.addDependency(mt));

    // Load balancer: HTTPS, HTTP redirects to it. WebSockets pass through an
    // ALB without extra settings; the idle timeout keeps quiet ones open.
    const alb = new elbv2.ApplicationLoadBalancer(this, 'Alb', {
      vpc,
      internetFacing: true,
      vpcSubnets: { subnetType: ec2.SubnetType.PUBLIC },
      idleTimeout: cdk.Duration.minutes(5),
      dropInvalidHeaderFields: true,
    });
    alb.addRedirect({ sourcePort: 80, targetPort: 443 });
    const https = alb.addListener('Https', {
      port: 443,
      certificates: [certificate],
      sslPolicy: elbv2.SslPolicy.RECOMMENDED_TLS,
    });
    https.addTargets('App', {
      port: APP_PORT,
      protocol: elbv2.ApplicationProtocol.HTTP,
      targets: [service],
      deregistrationDelay: cdk.Duration.seconds(10),
      healthCheck: {
        path: '/health',
        healthyHttpCodes: '200',
        interval: cdk.Duration.seconds(30),
        timeout: cdk.Duration.seconds(5),
        healthyThresholdCount: 2,
        unhealthyThresholdCount: 3,
      },
    });

    // The PRIMARY half of a Route 53 failover pair. It counts as healthy only
    // while the load balancer has a healthy task; otherwise Route 53 answers
    // with the SECONDARY record, the placeholder page (placeholder-stack.ts),
    // if it's deployed. On its own it works like a plain record.
    new route53.ARecord(this, 'AliasRecord', {
      zone,
      recordName: props.domainName,
      target: route53.RecordTarget.fromAlias(new targets.LoadBalancerTarget(alb, { evaluateTargetHealth: true })),
      failover: route53.Failover.PRIMARY,
      setIdentifier: 'app',
    });

    // A dashboard of how the server is keeping up: the service's CPU and
    // memory, and the once-a-minute vitals lines (gensymbiosis.vitals) read
    // with Logs Insights, so no custom metrics to pay for.
    const vitals = (q: string) => [`filter id = "gensymbiosis.vitals/world"`, q];
    const jvm = (q: string) => [`filter id = "gensymbiosis.vitals/jvm"`, q];
    const logGroupNames = [logGroup.logGroupName];
    const dashboard = new cloudwatch.Dashboard(this, 'Dashboard', {
      dashboardName: `${this.stackName}-keeping-up`,
      defaultInterval: cdk.Duration.hours(6),
    });
    dashboard.addWidgets(
      new cloudwatch.GraphWidget({
        title: 'Service CPU and memory (% of the task)',
        width: 12,
        left: [
          service.metricCpuUtilization({ period: cdk.Duration.minutes(1), statistic: 'Average' }),
          service.metricMemoryUtilization({ period: cdk.Duration.minutes(1), statistic: 'Average' }),
        ],
        leftYAxis: { min: 0, max: 110 },
      }),
      new cloudwatch.LogQueryWidget({
        title: 'JVM: CPU (% of one core) and GC (% of the minute)',
        width: 12,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.LINE,
        queryLines: jvm('stats max(data.cpu_pct) as cpu, max(data.gc_ms) / 600 as gc by bin(1m)'),
      }),
    );
    dashboard.addWidgets(
      new cloudwatch.LogQueryWidget({
        title: 'Each world over the dashboard\'s time range (120 ticks a minute is full speed)',
        width: 24,
        height: 6,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.TABLE,
        queryLines: vitals([
          'stats avg(data.ticks) as ticks_a_minute, min(data.ticks) as worst_minute,',
          '  max(data.tick_max) as longest_tick_ms, max(data.move_max) as longest_battle_ms,',
          '  sum(data.tick_retries) as tick_retries, sum(data.move_retries) as battle_retries,',
          '  max(data.behind_max) as latest_tick_ms, max(data.hosts) as most_robots',
          '  by data.env',
        ].join(' ')),
      }),
    );
    dashboard.addWidgets(
      new cloudwatch.LogQueryWidget({
        title: 'Home: ticks and battle steps a minute',
        width: 8,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.LINE,
        queryLines: vitals('filter data.env = "home" | stats max(data.ticks) as ticks, max(data.moves) / 5 as battle_steps_over_5 by bin(1m)'),
      }),
      new cloudwatch.LogQueryWidget({
        title: 'Home: longest tick and battle step (ms)',
        width: 8,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.LINE,
        queryLines: vitals('filter data.env = "home" | stats max(data.tick_max) as tick, max(data.move_max) as battle, max(data.send_max) as send by bin(1m)'),
      }),
      new cloudwatch.LogQueryWidget({
        title: 'Home: steps run again (swap! retries) and robots',
        width: 8,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.LINE,
        queryLines: vitals('filter data.env = "home" | stats max(data.tick_retries) as tick_retries, max(data.move_retries) as battle_retries, max(data.hosts) as robots by bin(1m)'),
      }),
    );
    dashboard.addWidgets(
      new cloudwatch.LogQueryWidget({
        title: 'Warnings and errors',
        width: 24,
        logGroupNames,
        view: cloudwatch.LogQueryVisualizationType.TABLE,
        queryLines: [
          'fields @timestamp, level, ns, msg',
          'filter level = "warn" or level = "error"',
          'sort @timestamp desc',
          'limit 50',
        ],
      }),
    );

    new cdk.CfnOutput(this, 'Url', { value: `https://${props.domainName}` });
    new cdk.CfnOutput(this, 'GoogleClientSecretName', { value: googleClientSecret.secretName });
    new cdk.CfnOutput(this, 'SessionSecretName', { value: sessionSecret.secretName });
    new cdk.CfnOutput(this, 'DataFileSystemId', {
      value: fileSystem.fileSystemId,
      description: 'Set dataFileSystemId to this to keep using it after a destroy',
    });
    new cdk.CfnOutput(this, 'ClusterName', { value: cluster.clusterName });
    new cdk.CfnOutput(this, 'ServiceName', { value: service.serviceName });
    new cdk.CfnOutput(this, 'LogGroupName', { value: logGroup.logGroupName });
    new cdk.CfnOutput(this, 'DashboardUrl', {
      value: `https://${this.region}.console.aws.amazon.com/cloudwatch/home?region=${this.region}#dashboards/dashboard/${dashboard.dashboardName}`,
    });
  }
}
