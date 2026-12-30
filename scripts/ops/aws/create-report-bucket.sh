#!/usr/bin/env bash
# 리포트 본문용 S3 버킷을 만들고 DB 6.1 규칙대로 설정한다. 다시 실행해도 같은 상태가 된다.
#   버전 관리 켬 · 퍼블릭 액세스 차단 · 서버 측 암호화 · TLS만 허용 · ACL 끔
# 사용: ./scripts/ops/aws/create-report-bucket.sh <bucket> <region> <env> [kms-key-id]
#   kms-key-id를 주면 SSE-KMS(버킷 키 사용), 없으면 SSE-S3(AES256, 최소 기준).
# 자격 증명은 AWS CLI 설정을 그대로 쓴다. 이 스크립트는 키를 받거나 저장하지 않는다.
set -euo pipefail

bucket="${1:?bucket name}"
region="${2:?region}"
env_name="${3:?env (dev|staging|prod)}"
kms_key_id="${4:-}"

account="$(aws sts get-caller-identity --query Account --output text)"
echo "account=$account region=$region bucket=$bucket env=$env_name"

if aws s3api head-bucket --bucket "$bucket" --expected-bucket-owner "$account" >/dev/null 2>&1; then
    echo "버킷이 이미 있습니다. 설정만 다시 적용합니다."
else
    # 없거나 남의 버킷이면 여기서 실패한다(남의 버킷을 건드리지 않는다).
    aws s3api create-bucket --bucket "$bucket" --region "$region" \
        --create-bucket-configuration "LocationConstraint=$region" \
        --object-ownership BucketOwnerEnforced >/dev/null
    aws s3api wait bucket-exists --bucket "$bucket" --expected-bucket-owner "$account"
    echo "버킷을 만들었습니다."
fi

own=(--bucket "$bucket" --expected-bucket-owner "$account")

aws s3api put-public-access-block "${own[@]}" --public-access-block-configuration \
    "BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true"

aws s3api put-bucket-ownership-controls "${own[@]}" \
    --ownership-controls 'Rules=[{ObjectOwnership=BucketOwnerEnforced}]'

aws s3api put-bucket-versioning "${own[@]}" --versioning-configuration Status=Enabled

if [ -n "$kms_key_id" ]; then
    encryption="{\"Rules\":[{\"ApplyServerSideEncryptionByDefault\":{\"SSEAlgorithm\":\"aws:kms\",\"KMSMasterKeyID\":\"$kms_key_id\"},\"BucketKeyEnabled\":true}]}"
else
    encryption='{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
fi
aws s3api put-bucket-encryption "${own[@]}" --server-side-encryption-configuration "$encryption"

policy="{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"DenyInsecureTransport\",\"Effect\":\"Deny\",\"Principal\":\"*\",\"Action\":\"s3:*\",\"Resource\":[\"arn:aws:s3:::$bucket\",\"arn:aws:s3:::$bucket/*\"],\"Condition\":{\"Bool\":{\"aws:SecureTransport\":\"false\"}}}]}"
aws s3api put-bucket-policy "${own[@]}" --policy "$policy"

aws s3api put-bucket-tagging "${own[@]}" \
    --tagging "TagSet=[{Key=project,Value=kharmine},{Key=env,Value=$env_name},{Key=purpose,Value=report-bodies}]"

echo "--- 적용된 설정 ---"
aws s3api get-bucket-location "${own[@]}" --output text
aws s3api get-bucket-versioning "${own[@]}" --query Status --output text
aws s3api get-public-access-block "${own[@]}" --query PublicAccessBlockConfiguration --output json
aws s3api get-bucket-encryption "${own[@]}" \
    --query 'ServerSideEncryptionConfiguration.Rules[0].ApplyServerSideEncryptionByDefault' --output json
aws s3api get-bucket-policy-status "${own[@]}" --query PolicyStatus.IsPublic --output text
aws s3api get-bucket-ownership-controls "${own[@]}" --query 'OwnershipControls.Rules[0].ObjectOwnership' --output text
