# ECS Fargate Deployment Steps (CLI Outline)

## 1) Create ECR and push image
```
aws ecr create-repository --repository-name order-api
aws ecr get-login-password --region <REGION> | docker login --username AWS --password-stdin <ACCOUNT_ID>.dkr.ecr.<REGION>.amazonaws.com

docker build -t order-api .
docker tag order-api:latest <ACCOUNT_ID>.dkr.ecr.<REGION>.amazonaws.com/order-api:latest
docker push <ACCOUNT_ID>.dkr.ecr.<REGION>.amazonaws.com/order-api:latest
```

## 2) Create SSM parameter for DB password
```
aws ssm put-parameter \
  --name /order-api/db/password \
  --type SecureString \
  --value "<DB_PASSWORD>" \
  --overwrite
```

## 3) Register task definition
```
aws ecs register-task-definition --cli-input-json file://deploy/ecs-task-def.json
```

## 4) Create ECS service (example)
```
aws ecs create-service \
  --cluster <CLUSTER_NAME> \
  --service-name order-api \
  --task-definition order-api \
  --desired-count 1 \
  --launch-type FARGATE \
  --network-configuration "awsvpcConfiguration={subnets=[<SUBNET_1>,<SUBNET_2>],securityGroups=[<SG_ID>],assignPublicIp=ENABLED}" \
  --load-balancers "targetGroupArn=<TG_ARN>,containerName=order-api,containerPort=8080"
```

## 5) ALB target group health check
- Path: `/health`
- Healthy HTTP codes: `200`
- Interval: 30s, timeout: 5s, healthy threshold: 2, unhealthy threshold: 2

## 6) RDS Postgres notes
- Engine: Postgres
- Public access: optional (prefer private + NAT for production)
- Storage: gp2/gp3
- Instance: db.t3.micro (Free Tier eligible when available)
