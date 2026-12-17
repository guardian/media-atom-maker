package com.gu.media.aws

import com.gu.media.Settings
import com.gu.media.aws.AwsV2Util.buildSync
import org.scanamo.Scanamo
import software.amazon.awssdk.services.dynamodb.{
  DynamoDbAsyncClient,
  DynamoDbClient,
  DynamoDbClientBuilder
}

trait DynamoAccess { this: Settings with AwsAccess =>
  lazy val dynamoTableName: String = sys.env.getOrElse(
    "ATOM_TABLE_NAME",
    getMandatoryString("aws.dynamo.tableName")
  )

  lazy val publishedDynamoTableName: String = getMandatoryString(
    "aws.dynamo.publishedTableName"
  )

  lazy val previewReindexTableName: String = getMandatoryString(
    "aws.dynamo.previewReindexTableName"
  )
  lazy val publishedReindexTableName: String = getMandatoryString(
    "aws.dynamo.publishedReindexTableName"
  )

  private def getTableName(itemType: String, stage: String): String =
    s"$app-$stage-$itemType-table"

  lazy val plutoCommissionTableName: String =
    getTableName("pluto-commissions", stage = stage)
  lazy val plutoProjectTableName: String =
    getTableName("pluto-projects", stage = stage)
  lazy val iconikWorkingGroupTableName: String =
    s"${getTableName(
        "iconik-working-groups",
        stage = if (stage == "DEV") "CODE" else stage
      )}-v2"
  lazy val iconikCommissionTableName: String =
    s"${getTableName(
        "iconik-commissions",
        stage = if (stage == "DEV") "CODE" else stage
      )}-v2"
  lazy val iconikProjectTableName: String =
    s"${getTableName(
        "iconik-projects",
        stage = if (stage == "DEV") "CODE" else stage
      )}-v2"
  lazy val iconikAssetAtomTableName: String =
    s"${getTableName(
        "iconik-asset-atoms",
        stage = if (stage == "DEV") "CODE" else stage
      )}-v2"
  lazy val mediaAtomPublishSettingsTableName: String =
    s"${getTableName("media-atom-publish-settings", stage = stage)}"

  lazy val dynamoDbSdkV2: DynamoDbClient =
    buildSync[DynamoDbClient, DynamoDbClientBuilder](
      DynamoDbClient.builder(),
      credentials.instance.awsV2Creds,
      awsV2Region
    )

  lazy val dynamoDbAsyncSdkV2: DynamoDbAsyncClient =
    DynamoDbAsyncClient
      .builder()
      .credentialsProvider(credentials.instance.awsV2Creds)
      .region(awsV2Region)
      .build()

  lazy val scanamo: Scanamo = Scanamo(dynamoDbSdkV2)
}
