/*
 * Copyright 2025 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.charitiesclaimsvalidation.services

import play.api.test.Helpers.*
import uk.gov.hmrc.charitiesclaimsvalidation.models.domain.errors.{BadSheetNameException, NotAnOdsFileException}
import uk.gov.hmrc.charitiesclaimsvalidation.models.validation.*
import uk.gov.hmrc.charitiesclaimsvalidation.services.OdsReaderServiceSpec.*
import uk.gov.hmrc.charitiesclaimsvalidation.services.documentvalidation.OdsReaderService.{cellFromDocument, extractSheetName, rowsFromDocument, withDocument, withDocumentStream}
import uk.gov.hmrc.charitiesclaimsvalidation.util.BaseSpec

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.{ZipEntry, ZipOutputStream}
import org.scalatest.Inside

import scala.util.{Failure, Success}

class OdsReaderServiceSpec extends BaseSpec with Inside {

  "OdsReaderService" - {
    "read an ods document and extract the values as strings" in {
      val result = await(withDocument(OtherIncomeGoodDataPath)(doc => rowsFromDocument[OtherIncomeRow](doc, OtherIncomeRow.layout))).map(_.head)

      result shouldBe Success(OtherIncomeRow("1", "Test User", "01/01/2025", "1234.00", "56.00"))
    }

    "read an ods document and extract a single cell value as string" in {
      val result =
        await(withDocument(OtherIncomeGoodDataPath)(doc => cellFromDocument(doc, OtherIncomeRow.ADJ_OTHER_INCOME_PREV_CLAIM_FIELD)))

      result shouldBe Success("78.00")
    }

    "read using remote Url" in {
      val fileUrl =
        new java.io.File(OtherIncomeGoodDataPath).toURI.toURL.toString

      val result = await(withDocumentStream(fileUrl)(doc => rowsFromDocument[OtherIncomeRow](doc, OtherIncomeRow.layout))).map(_.head)

      result shouldBe Success(OtherIncomeRow("1", "Test User", "01/01/2025", "1234.00", "56.00"))
    }

    "read Community Building data from ods document" in {
      val result = await(withDocument(CommunityBuildingGoodDataPath)(doc => rowsFromDocument[CommunityBuildingRow](doc, CommunityBuildingRow.layout)))
        .map(_.head)

      inside(result) { case Success(row) =>
        row.item should not be empty
        row.buildingName should not be empty
        row.firstLineOfAddress should not be empty
        row.postcode should not be empty
        row.taxYear1 should not be empty
        row.amount1 should not be empty
      }
    }

    "return empty list when rowsFromDocument encounters out-of-bounds row indices" in {
      val outOfBoundsLayout = SheetLayout(rowRange = 99999 to 99999, cellRange = 0 to 5)

      val result = await(withDocument(OtherIncomeGoodDataPath)(doc => rowsFromDocument[OtherIncomeRow](doc, outOfBoundsLayout)))

      result shouldBe Success(List.empty)
    }

    "return empty string for cellFromDocument when row index is out of bounds" in {
      val outOfBoundsCell = SheetCell(rowIndex = 99999, cellIndex = 0)

      val result = await(withDocument(OtherIncomeGoodDataPath)(doc => cellFromDocument(doc, outOfBoundsCell)))

      result shouldBe Success("")
    }

    "return empty string for cellFromDocument when cell index is out of bounds" in {
      val outOfBoundsCell = SheetCell(rowIndex = 24, cellIndex = 99999)

      val result = await(withDocument(OtherIncomeGoodDataPath)(doc => cellFromDocument(doc, outOfBoundsCell)))

      result shouldBe Success("")
    }

    "read Gift Aid data from ods document with columns expanded when row has an attribute number columns repeated" in {
      val result = await(withDocument(GiftAidGoodDataPath)(doc => rowsFromDocument[GiftAidDonationRow](doc, GiftAidDonationRow.layout)))

      inside(result.map(_.headOption)) { case Success(Some(row)) =>
        row.donationItem should not be empty
        row.donorTitle should not be empty
        row.donorFirstName should not be empty
        row.donorLastName should not be empty
        row.donorHouse should not be empty
        row.donorPostcode should not be empty
        row.donationDate should not be empty
        row.donationAmount should not be empty
      }

      inside(result.map(_.lift(2))) { case Success(Some(row)) =>
        row.donationItem shouldBe "3"
        row.aggregatedDonations shouldBe "One off Gift Aid donations"
      }
    }

    "read Gift Aid data from ods document with rows expanded when row has an attribute number rows repeated, " +
      "text:s, text:span, text:c attribute correctly parsed" in {
        val result =
          await(withDocument(GiftAidGoodDataWithAttributesPath)(doc => rowsFromDocument[GiftAidDonationRow](doc, GiftAidDonationRow.layout)))

        inside(result) { case Success(rows) =>
          rows.size shouldBe 7
          rows shouldBe expectedResultGiftDataWithAttributes
        }
      }

    "read Other Income data from ods document with rows expanded when row has an attribute number rows repeated, " +
      "text:s, text:span, text:c attribute correctly parsed" in {
        val result = await(withDocument(OtherIncomeGoodDataWithAttributesPath)(doc => rowsFromDocument[OtherIncomeRow](doc, OtherIncomeRow.layout)))

        result shouldBe Success(expectedResultOtherIncomeWithAttributes)
      }

    "read Community building data from ods document with rows expanded when row has an attribute number rows repeated, " +
      "text:s, text:span, text:c attribute correctly parsed" in {
        val result = await(
          withDocument(CommunityBuildingGoodDataWithAttributesPath)(doc => rowsFromDocument[CommunityBuildingRow](doc, CommunityBuildingRow.layout))
        )

        result shouldBe Success(expectedResultCommBuidingWithAttributes)
      }

    "read Connected Charities data from ods document with rows expanded when row has an attribute number rows repeated, " +
      "text:s, text:span, text:c attribute correctly parsed" in {
        val result = await(
          withDocument(connectedCharitiesGoodDataWithAttributesPath)(doc =>
            rowsFromDocument[ConnectedCharitiesRow](doc, ConnectedCharitiesRow.layout)
          )
        )

        result shouldBe Success(expectedResultConnectedCharitiesWithAttributes)
      }

    "raise NotAnOdsFileException when a file has no content.xml" in {
      val notAnOds = zipContaining("xl/workbook.xml" -> "<workbook/>")

      val result = await(withDocument(notAnOds.toString)(doc => rowsFromDocument[OtherIncomeRow](doc, OtherIncomeRow.layout)))

      inside(result) { case Failure(e) =>
        e shouldBe a[NotAnOdsFileException]
      }
    }

    "raise NotAnOdsFileException when a remote file has no content.xml" in {
      val fileUrl = zipContaining("xl/workbook.xml" -> "<workbook/>").toUri.toURL.toString

      val result = await(withDocumentStream(fileUrl)(doc => rowsFromDocument[OtherIncomeRow](doc, OtherIncomeRow.layout)))

      inside(result) { case Failure(e) =>
        e shouldBe a[NotAnOdsFileException]
      }
    }

    "raise BadSheetNameException when the document contains no sheets" in {
      val noSheets = zipContaining("content.xml" -> "<office:document-content xmlns:office=\"urn:oasis:office\"/>")

      val result = await(withDocument(noSheets.toString)(doc => extractSheetName(doc)))

      inside(result) { case Failure(e) =>
        e shouldBe a[BadSheetNameException]
      }
    }
  }
}

object OdsReaderServiceSpec {

  /* Builds a malformed .ods in a temp file */
  def zipContaining(entries: (String, String)*): Path = {
    val zipPath = Files.createTempFile("not-an-ods", ".ods")
    val out     = new ZipOutputStream(Files.newOutputStream(zipPath))

    try
      entries.foreach { case (name, contents) =>
        out.putNextEntry(new ZipEntry(name))
        out.write(contents.getBytes(StandardCharsets.UTF_8))
        out.closeEntry()
      }
    finally out.close()

    zipPath.toFile.deleteOnExit()
    zipPath
  }

  val OtherIncomeGoodDataPath                     = "test/resources/otherincome/other_income_schedule-GoodData.ods"
  val OtherIncomeGoodDataWithAttributesPath       = "test/resources/otherincome/other_income_schedule-GoodDataWithAttributes.ods"
  val CommunityBuildingGoodDataPath               = "test/resources/communitybuildings/community_buildings_excel-GoodData.ods"
  val GiftAidGoodDataPath                         = "test/resources/giftAid/Gift-Aid-Schedule-Excel-GoodData.ods"
  val GiftAidGoodDataWithAttributesPath           = "test/resources/giftAid/Gift-Aid-Schedule-Excel-GoodDataWithAttributes.ods"
  val CommunityBuildingGoodDataWithAttributesPath = "test/resources/communitybuildings/community_buildings_excel-GoodDataWithAttributes.ods"
  val connectedCharitiesGoodDataWithAttributesPath =
    "test/resources/connectedCharities/connected_charities_schedule__Excel_GoodDataWithAttributes.ods"
  val expectedResultGiftDataWithAttributes: Seq[GiftAidDonationRow] = List(
    GiftAidDonationRow("1", "Prof", "Henry", "House Martin", "152A", "M99 2QD", "", "", "24/03/2015", "240.00"),
    GiftAidDonationRow("2", "Mr", "John", "Smith", "100      Champs Elysees,\n Paris", "X", "", "", "24/06/2015", "250.00"),
    GiftAidDonationRow("3", "", "", "", "", "", "One off Gift Aid donations", "", "31/03/2015", "880.00"),
    GiftAidDonationRow("4", "Miss", "B", "Chaudry", "21", "L43 4FB", "", "Yes", "26/04/2015", "80.00"),
    GiftAidDonationRow("4", "Miss", "B", "Chaudry", "21", "L43 4FB", "", "Yes", "26/04/2015", "80.00"),
    GiftAidDonationRow("4", "Miss", "B", "Chaudry", "21", "L43 4FB", "", "Yes", "28/02/2025", "80.00"),
    GiftAidDonationRow("1000", "Mr", "happy", "House del", "152A", "M99 2QD", "", "", "28/03/2015", "240.00")
  )

  val expectedResultCommBuidingWithAttributes: Seq[CommunityBuildingRow] = List(
    CommunityBuildingRow("1", "The Vault - Test name", "50 \"Helloworld\" lane", "L20 3UD", "2023", "1500.00", "2024", "2500.00"),
    CommunityBuildingRow("2", "Test        Building        Name", "39\n    Kingsbury.\nStreet", "L20 3UD", "2025", "2000.00", "", ""),
    CommunityBuildingRow("3", "Bootle Village\n\nHall", "Address:            '11A Grange Road'", "L20 1KL", "2025", "1750.00", "", ""),
    CommunityBuildingRow("4", "Name: John  Doe", "Address:  123\nLM:\nWillow school", "NE17 0FG", "2022", "3890.00", "", ""),
    CommunityBuildingRow("500", "500th Building", "120 Backworth park", "NE17 0FG", "2024", "3456.00", "", "")
  )

  val expectedResultOtherIncomeWithAttributes: Seq[OtherIncomeRow] = List(
    OtherIncomeRow("1", "Test           User\nOther", "01/01/2025", "1234.00", "56.00"),
    OtherIncomeRow("2", "Other income user", "28/02/2024", "2345.00", "87.00"),
    OtherIncomeRow("200", "200th User", "03/05/2024", "6000.00", "80.00")
  )

  val expectedResultConnectedCharitiesWithAttributes: Seq[ConnectedCharitiesRow] = List(
    ConnectedCharitiesRow("1", "Save the Children --- \nUK Trust", "CW789"),
    ConnectedCharitiesRow("4", "Test Charity", "CW123"),
    ConnectedCharitiesRow("4", "Test Charity", "CW123"),
    ConnectedCharitiesRow("4", "Test Charity", "CW123"),
    ConnectedCharitiesRow("4", "Test Charity", "CW123"),
    ConnectedCharitiesRow("200", "200th Charity", "CW777")
  )
}
