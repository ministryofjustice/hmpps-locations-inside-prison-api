package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.assertj.core.api.Assertions.assertThat
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateUploadDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.InactiveStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.EXPECTED_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.AccommodationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Capacity
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Cell
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ConvertedCellType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.DeactivatedReason
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.SpecialistCellType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.cellcertupload.CellCertificateUpload
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.cellcertupload.CellCertificateUploadLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.cellcertupload.CellCertificateUploadLocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.cellcertupload.CellCertificateUploadStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.CellCertificateUploadRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.buildCell
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.CellCertificateUploadProcessingService
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.UPDATE_CELL_CERTIFICATE_QUEUE_CONFIG_KEY
import uk.gov.justice.hmpps.sqs.HmppsQueue
import uk.gov.justice.hmpps.sqs.HmppsQueueService
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Capacity as CapacityDto

class CellCertificateUploadProcessingIntTest : CommonDataTestBase() {

  @Autowired
  lateinit var cellCertificateUploadRepository: CellCertificateUploadRepository

  @Autowired
  lateinit var hmppsQueueService: HmppsQueueService

  @Autowired
  lateinit var processingService: CellCertificateUploadProcessingService

  private val uploadQueue by lazy { hmppsQueueService.findByQueueId(UPDATE_CELL_CERTIFICATE_QUEUE_CONFIG_KEY) as HmppsQueue }

  @BeforeEach
  fun cleanUp() {
    uploadQueue.sqsClient.purgeAndAwaitEmpty(uploadQueue.queueUrl)
    cellCertificateUploadRepository.deleteAll()
  }

  @Test
  fun `processes an upload, identifies INACTIVE_TEMP cells and generates a current certificate`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    val body = jsonString(
      UpdateCapacityRequest(
        locations = mapOf(
          // active cell, max capacity raised 2 -> 3 and certified working capacity reduced 2 -> 1. The max
          // capacity is applied; the working capacity is not, but the certificate still records it.
          cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 3, workingCapacity = 1, certifiedNormalAccommodation = 2),
          // active cell, no change
          cell2.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
          // temporarily inactive cell that keeps a working capacity -> must become INACTIVE_TEMP
          inactiveCellB3001.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        ),
      ),
    )

    webTestClient.post().uri("/locations/bulk/update-cell-certificate/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(body)
      .exchange()
      .expectStatus().isAccepted

    // wait for the asynchronous processing to finish
    await untilAsserted {
      val upload = cellCertificateUploadRepository.findAll().firstOrNull()
      assertThat(upload?.status).isEqualTo(CellCertificateUploadStatus.FINISHED)
    }

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.cellCertificateId).isNotNull()
      // the import request details page finds the ingestion through this link
      assertThat(upload.certificationApprovalRequestId).isNotNull()
      assertThat(upload.processedRecords).isEqualTo(2) // cell1 changed + inactive cell flagged
      assertThat(upload.skippedRecords).isEqualTo(1) // cell2 unchanged
      assertThat(upload.failedRecords).isEqualTo(0)
      assertThat(upload.discrepancyRecords).isEqualTo(1) // cell1 keeps a working capacity of 2, certified at 1

      val rows = upload.locations.associateBy { it.locationKey }
      with(rows.getValue(cell1.getKey())) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(previousWorkingCapacity).isEqualTo(2)
        assertThat(workingCapacity).isEqualTo(1)
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(maxCapacityMismatch).isFalse()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
      }
      with(rows.getValue(cell2.getKey())) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.SKIPPED)
        assertThat(workingCapacityMismatch).isFalse()
      }
      with(rows.getValue(inactiveCellB3001.getKey())) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
      }
    }

    // the upload applied the max capacity but left the prison's own working capacity alone
    withReloadedCell1 {
      assertThat(getMaxCapacity()).isEqualTo(3)
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
    }

    // the temporarily inactive cell is now flagged INACTIVE_TEMP
    val reloadedInactiveCell = cellRepository.findById(inactiveCellB3001.id!!).get()
    assertThat(reloadedInactiveCell.isShortTermInactive()).isTrue()

    // a current certificate was generated that keeps the temp-inactive cell's working capacity
    val certificate = cellCertificateRepository.findByPrisonIdAndCurrentIsTrue("MDI")
    assertThat(certificate).isNotNull
    val inactiveCellOnCert = certificate!!.findLocationInCertificate(inactiveCellB3001.getPathHierarchy())
    assertThat(inactiveCellOnCert?.workingCapacity).isEqualTo(2)
    // the certificate records what the upload said, not what the location kept
    with(certificate.findLocationInCertificate(cell1.getPathHierarchy())!!) {
      assertThat(workingCapacity).isEqualTo(1)
      assertThat(maxCapacity).isEqualTo(3)
    }
    // total working capacity = cell1 (1) + cell2 (2) + temp-inactive cell (2)
    assertThat(certificate.totalWorkingCapacity).isEqualTo(5)

    // a LOCATION_AMENDED event is raised for the cell whose capacity changed (cell1) and its parents.
    // cell2 (unchanged) and inactiveCellB3001 (INACTIVE_TEMP flag only, no capacity value change) raise none.
    getDomainEvents(3).let { events ->
      assertThat(events.map { it.eventType to it.additionalInformation?.key }).containsExactlyInAnyOrder(
        "location.inside.prison.amended" to cell1.getKey(),
        "location.inside.prison.amended" to landingZ1.getKey(),
        "location.inside.prison.amended" to wingZ.getKey(),
      )
    }
  }

  @Test
  fun `re-processing a finished upload does not create a second current certificate`() {
    val body = jsonString(
      UpdateCapacityRequest(
        locations = mapOf(
          cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2),
        ),
      ),
    )

    webTestClient.post().uri("/locations/bulk/update-cell-certificate/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(body)
      .exchange()
      .expectStatus().isAccepted

    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().firstOrNull()?.status).isEqualTo(CellCertificateUploadStatus.FINISHED)
    }
    val uploadId = cellCertificateUploadRepository.findAll().first().id!!

    // re-send the same START_PROCESSING message - the status guard must prevent re-processing
    processingService.process(uploadId)

    assertThat(cellCertificateRepository.findByPrisonIdOrderByApprovedDateDesc("MDI").filter { it.toDto().current }).hasSize(1)
  }

  @Test
  fun `concurrent processing of the same upload creates only one certificate`() {
    // Build a PENDING upload directly (a single no-change row) without sending an SQS message, so the test
    // controls when processing is invoked. cell2 already has 2/2/2, so the row is a no-op (SKIPPED); this
    // isolates the test to the claim/finish concurrency rather than capacity validation.
    val uploadId = TransactionTemplate(transactionManager).execute {
      val upload = CellCertificateUpload(
        prisonId = "MDI",
        requestedBy = "TEST_USER",
        requestedDate = LocalDateTime.now(),
        totalRecords = 1,
      ).apply {
        addLocation(
          CellCertificateUploadLocation(
            locationKey = cell2.getKey(),
            maxCapacity = 2,
            workingCapacity = 2,
            certifiedNormalAccommodation = 2,
          ),
        )
      }
      cellCertificateUploadRepository.save(upload).id!!
    }

    // Simulate the same SQS message being redelivered to several pods at once. Without the pessimistic
    // claim each run would create its own certificate (the bug); the lock must serialise them to one.
    val threadCount = 3
    val startLatch = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(threadCount)
    try {
      val futures = (1..threadCount).map {
        executor.submit {
          startLatch.await()
          processingService.process(uploadId)
        }
      }
      startLatch.countDown()
      futures.forEach { it.get(30, TimeUnit.SECONDS) }
    } finally {
      executor.shutdownNow()
    }

    TransactionTemplate(transactionManager).execute {
      assertThat(cellCertificateUploadRepository.findById(uploadId).get().status).isEqualTo(CellCertificateUploadStatus.FINISHED)
    }
    assertThat(cellCertificateRepository.findByPrisonIdOrderByApprovedDateDesc("MDI")).hasSize(1)
  }

  @Test
  fun `a location that cannot be found is recorded as a failure`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    val body = jsonString(
      UpdateCapacityRequest(
        locations = mapOf(
          // existing cell, working capacity reduced 2 -> 1
          cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2),
          // non-existent location -> must be recorded as FAILED, not skipped
          "MDI-Z-9-999" to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 1),
        ),
      ),
    )

    webTestClient.post().uri("/locations/bulk/update-cell-certificate/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(body)
      .exchange()
      .expectStatus().isAccepted

    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().firstOrNull()?.status).isEqualTo(CellCertificateUploadStatus.FINISHED)
    }

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      // cell1's only change was its working capacity, which an ingestion never applies
      assertThat(upload.processedRecords).isEqualTo(0)
      assertThat(upload.skippedRecords).isEqualTo(1)
      assertThat(upload.failedRecords).isEqualTo(1) // the missing location
      with(upload.locations.associateBy { it.locationKey }.getValue("MDI-Z-9-999")) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.FAILED)
        assertThat(message).isEqualTo("Location not found on Residential locations")
        assertThat(hasDiscrepancy()).isFalse()
      }
    }
  }

  @Test
  fun `a second upload regenerates the certificate from the updated capacities`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    // first ingestion: reduce cell1 working capacity 2 -> 1, creating the current certificate
    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2)),
    )
    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().count { it.status == CellCertificateUploadStatus.FINISHED }).isEqualTo(1)
    }
    assertThat(
      cellCertificateRepository.findByPrisonIdAndCurrentIsTrue("MDI")!!
        .findLocationInCertificate(cell1.getPathHierarchy())?.workingCapacity,
    ).isEqualTo(1)

    // second ingestion: raise cell1 working capacity 1 -> 2. The regenerated certificate must reflect this,
    // not clone the stale value from the previous certificate.
    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().count { it.status == CellCertificateUploadStatus.FINISHED }).isEqualTo(2)
    }

    val certificate = cellCertificateRepository.findByPrisonIdAndCurrentIsTrue("MDI")
    assertThat(certificate).isNotNull
    val cell1OnCert = certificate!!.findLocationInCertificate(cell1.getPathHierarchy())
    assertThat(cell1OnCert?.workingCapacity).isEqualTo(2)
    assertThat(cell1OnCert?.maxCapacity).isEqualTo(2)
  }

  @Test
  fun `an ingestion never moves the working capacity but the certificate takes the uploaded value`() {
    // Jira scenario 1: occupancy would allow the reduction, but ingestion must not make it anyway
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), true, numberOfPrisonersInCell = 1)
    val previousMark = "P".repeat(30)
    val newMark = "N".repeat(30)
    TransactionTemplate(transactionManager).executeWithoutResult {
      cellRepository.findById(cell1.id!!).get().cellMark = previousMark
    }

    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(
          maxCapacity = 2,
          workingCapacity = 1,
          certifiedNormalAccommodation = 1,
          cellMark = newMark,
          inCellSanitation = true,
        ),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.discrepancyRecords).isEqualTo(1)
      with(upload.locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(maxCapacityMismatch).isFalse()
        assertThat(certifiedNormalAccommodationMismatch).isFalse()
        assertThat(previousWorkingCapacity).isEqualTo(2)
        assertThat(cellMark).isEqualTo(newMark)
        assertThat(previousCellMark).isEqualTo(previousMark)
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
      }
    }

    // the location keeps its working capacity, but everything else the upload asked for is applied
    withReloadedCell1 {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(1)
      assertThat(getDoorCellMark()).isEqualTo(newMark)
      assertThat(getSanitationOfCell()).isTrue()
    }

    with(currentCertificateFor(cell1)) {
      assertThat(workingCapacity).isEqualTo(1)
      assertThat(maxCapacity).isEqualTo(2)
      assertThat(certifiedNormalAccommodation).isEqualTo(1)
      assertThat(toDto(traverseDown = false).cellMark).isEqualTo(newMark)
    }
  }

  @Test
  fun `the rest of the row is still applied when the cell holds more prisoners than the uploaded working capacity`() {
    // Jira scenario 2: this row used to fail outright, discarding the CNA, cell mark and sanitation with it
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), true, numberOfPrisonersInCell = 2)

    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(
          maxCapacity = 2,
          workingCapacity = 1,
          certifiedNormalAccommodation = 1,
          cellMark = "Z1-NEW",
          inCellSanitation = true,
        ),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
      }
    }

    withReloadedCell1 {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(1)
      assertThat(getDoorCellMark()).isEqualTo("Z1-NEW")
      assertThat(getSanitationOfCell()).isTrue()
    }

    assertThat(currentCertificateFor(cell1).workingCapacity).isEqualTo(1)
  }

  @Test
  fun `a max capacity that would fall below occupancy is retained but still certified`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), true, numberOfPrisonersInCell = 2)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 1, workingCapacity = 1, certifiedNormalAccommodation = 1)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(maxCapacityMismatch).isTrue()
        assertThat(workingCapacityMismatch).isTrue()
        // the CNA the upload asked for was still applied
        assertThat(certifiedNormalAccommodationMismatch).isFalse()
      }
    }

    withReloadedCell1 {
      assertThat(getMaxCapacity()).isEqualTo(2)
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(1)
    }

    with(currentCertificateFor(cell1)) {
      assertThat(maxCapacity).isEqualTo(1)
      assertThat(workingCapacity).isEqualTo(1)
    }
  }

  @Test
  fun `cells whose working capacity already matches the uploaded value are not flagged`() {
    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.discrepancyRecords).isEqualTo(0)
      with(upload.locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.SKIPPED)
        assertThat(hasDiscrepancy()).isFalse()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.NO_CHANGES_REQUIRED_MESSAGE)
      }
    }
  }

  @Test
  fun `a cell that only differs on working capacity is counted as needing review even though nothing changed`() {
    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.processedRecords).isEqualTo(0)
      assertThat(upload.skippedRecords).isEqualTo(1)
      assertThat(upload.discrepancyRecords).isEqualTo(1)
      with(upload.locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.SKIPPED)
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
      }
    }

    assertThat(currentCertificateFor(cell1).workingCapacity).isEqualTo(1)
  }

  @Test
  fun `an uploaded max capacity of zero is certified as zero and only floored to one on the location`() {
    val emptyCell = saveCellHoldingNoPrisoners("Z-2-001")
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(emptyCell.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(emptyCell.getKey() to CellCapacityUpdateDetail(maxCapacity = 0, workingCapacity = 0, certifiedNormalAccommodation = 0)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      // rounding a max capacity of zero up to one is not something a user can resolve, so it is not a discrepancy
      assertThat(upload.discrepancyRecords).isEqualTo(0)
      with(upload.locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(maxCapacityMismatch).isFalse()
        assertThat(hasDiscrepancy()).isFalse()
        // the report shows the value the location took, not the certified zero
        assertThat(appliedMaxCapacity).isEqualTo(1)
      }
    }

    // the location cannot hold a max capacity of zero, so it takes the floor of one ...
    TransactionTemplate(transactionManager).executeWithoutResult {
      with(cellRepository.findById(emptyCell.id!!).get()) {
        assertThat(getMaxCapacity()).isEqualTo(1)
        assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(0)
      }
    }

    // ... but the certificate records the value the prison actually uploaded
    with(currentCertificateFor(emptyCell)) {
      assertThat(maxCapacity).isEqualTo(0)
      assertThat(workingCapacity).isEqualTo(0)
      assertThat(certifiedNormalAccommodation).isEqualTo(0)
    }
  }

  @Test
  fun `a max capacity of zero the location cannot take is still certified as zero and reported`() {
    // cell2 holds a working capacity of 2, so it cannot be reduced to the floor of one
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell2.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell2.getKey() to CellCapacityUpdateDetail(maxCapacity = 0, workingCapacity = 0, certifiedNormalAccommodation = 0)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(maxCapacityMismatch).isTrue()
        assertThat(appliedMaxCapacity).isEqualTo(2)
        // the CNA the upload asked for was still applied
        assertThat(certifiedNormalAccommodationMismatch).isFalse()
      }
    }

    TransactionTemplate(transactionManager).executeWithoutResult {
      with(cellRepository.findById(cell2.id!!).get()) {
        assertThat(getMaxCapacity()).isEqualTo(2)
        assertThat(getCertifiedNormalAccommodation()).isEqualTo(0)
      }
    }

    assertThat(currentCertificateFor(cell2).maxCapacity).isEqualTo(0)
  }

  @Test
  fun `a cell that has never held a working capacity takes the certified value`() {
    // The shape a prison migrating off NOMIS arrives in: a CNA was held, a working capacity never was.
    val cell = saveCellWithoutWorkingCapacity("Z-2-010", certifiedNormalAccommodation = 2)
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.discrepancyRecords).isEqualTo(0)
      with(upload.locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(workingCapacityMismatch).isFalse()
        assertThat(hasDiscrepancy()).isFalse()
        assertThat(previousWorkingCapacity).isEqualTo(0)
        // the report shows the change and says why the location moved
        assertThat(appliedWorkingCapacity).isEqualTo(2)
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_TAKEN_FROM_CERTIFICATE_MESSAGE)
      }
    }

    withReloadedCell(cell) {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getMaxCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(2)
    }

    assertThat(currentCertificateFor(cell).workingCapacity).isEqualTo(2)
  }

  @Test
  fun `raising the working capacity from zero also lets the max capacity and CNA through`() {
    // Previously the retained zero tripped the "normal accommodation must not have a working capacity of 0"
    // rule, so every candidate failed and the max capacity and CNA were dropped along with it.
    val cell = saveCellWithoutWorkingCapacity("Z-2-011")
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 3, workingCapacity = 2, certifiedNormalAccommodation = 3)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(hasDiscrepancy()).isFalse()
        assertThat(appliedMaxCapacity).isEqualTo(3)
        assertThat(appliedWorkingCapacity).isEqualTo(2)
      }
    }

    withReloadedCell(cell) {
      assertThat(getMaxCapacity()).isEqualTo(3)
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(3)
    }
  }

  @Test
  fun `a certified working capacity below the cell's occupancy is refused and reported`() {
    val cell = saveCellWithoutWorkingCapacity("Z-2-012", certifiedNormalAccommodation = 2)
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell.getPathHierarchy()), true, numberOfPrisonersInCell = 2)

    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
        assertThat(appliedWorkingCapacity).isEqualTo(0)
      }
    }

    // the cell keeps its zero, and the certificate still records what the prison uploaded
    withReloadedCell(cell) {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(0)
    }
    assertThat(currentCertificateFor(cell).workingCapacity).isEqualTo(1)
  }

  @Test
  fun `a cell that already holds a working capacity keeps it even when the certificate is higher`() {
    // The rule is narrow on purpose - only a cell that has never held a working capacity takes the
    // certified one. Everything else still keeps its own in both directions.
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 3, workingCapacity = 3, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.WORKING_CAPACITY_MISMATCH_MESSAGE)
        assertThat(appliedWorkingCapacity).isEqualTo(2)
      }
    }

    withReloadedCell1 {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getMaxCapacity()).isEqualTo(3)
    }
    assertThat(currentCertificateFor(cell1).workingCapacity).isEqualTo(3)
  }

  @Test
  fun `a cell kept above lower certified capacities after an import can then be changed to match the certificate`() {
    // The import certifies max 1 / working 1 on a cell holding 2 / 2. It keeps the working capacity of 2, so a max
    // capacity of 1 cannot be applied either: only the CNA of 1 goes on, and the cell is left above its certificate.
    TransactionTemplate(transactionManager).executeWithoutResult {
      configurationRepository.findById("MDI").get().certificationApprovalRequired = true
    }
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 1, workingCapacity = 1, certifiedNormalAccommodation = 1)),
      reasonForChange = "Reimported certificate",
    )
    awaitUploadFinished()

    withReloadedCell1 {
      assertThat(getMaxCapacity()).isEqualTo(2)
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(1)
    }
    with(currentCertificateFor(cell1)) {
      assertThat(maxCapacity).isEqualTo(1)
      assertThat(workingCapacity).isEqualTo(1)
      assertThat(certifiedNormalAccommodation).isEqualTo(1)
    }
    // the CNA change raises an amended event for the cell and its parents
    getDomainEvents(3)

    // The user then sets the cell to the certified values. Nothing on the certificate changes, so the cell is
    // updated straight away with no approval request.
    webTestClient.put().uri("/locations/${cell1.id}/capacity")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(jsonString(CapacityChangeRequest(maxCapacity = 1, workingCapacity = 1, certifiedNormalAccommodation = 1)))
      .exchange()
      .expectStatus().isOk

    withReloadedCell1 {
      assertThat(getMaxCapacity()).isEqualTo(1)
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(1)
      assertThat(getCertifiedNormalAccommodation()).isEqualTo(1)
      assertThat(hasPendingCertificationApproval()).isFalse()
    }
    with(currentCertificateFor(cell1)) {
      assertThat(maxCapacity).isEqualTo(1)
      assertThat(workingCapacity).isEqualTo(1)
    }
    getDomainEvents(3).let { events ->
      assertThat(events.map { it.eventType to it.additionalInformation?.key }).containsExactlyInAnyOrder(
        "location.inside.prison.amended" to cell1.getKey(),
        *cell1.getParentLocations().map { "location.inside.prison.amended" to it.getKey() }.toTypedArray(),
      )
    }
  }

  @Test
  fun `a temporary change to zero on an inactive cell certified at its own values keeps the working capacity it holds`() {
    // An inactive cell reports a working capacity of 0, so a temporary request for 0 shows no difference from the
    // cell and none from the certificate on max capacity or CNA. It does not match the certificate's working
    // capacity of 2, so it must stay a no-op rather than overwrite the value the cell keeps for reactivation.
    certifyInactiveCellB3001(workingCapacity = 2)

    putCapacity(inactiveCellB3001, maxCapacity = 2, workingCapacity = 0, cna = 2, temporaryWorkingCapacityChange = true)

    withReloadedCell(inactiveCellB3001) {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(hasPendingCertificationApproval()).isFalse()
    }
  }

  @Test
  fun `a change matching the certificate does not overwrite the working capacity an inactive cell holds`() {
    // The certificate holds a working capacity of 0 for the inactive cell, which keeps 2 for when it is reactivated.
    certifyInactiveCellB3001(workingCapacity = 0)

    putCapacity(inactiveCellB3001, maxCapacity = 2, workingCapacity = 0, cna = 2, temporaryWorkingCapacityChange = false)

    withReloadedCell(inactiveCellB3001) {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
      assertThat(hasPendingCertificationApproval()).isFalse()
    }
  }

  /** Certifies the inactive cell (holding 2 / 2 / 2) at a prison that requires approval. */
  @Test
  fun `a converted room does not make a wing certified at zero look temporarily inactive (MAPA-561)`() {
    val office = saveConvertedCell("Z-2-030", ConvertedCellType.OFFICE)
    deactivateWingZ()
    assertThat(storedCellState(office.id!!).temporarilyOffCellCert).isFalse()

    // rooms marked before this was corrected still hold the marker
    TransactionTemplate(transactionManager).executeWithoutResult {
      cellRepository.findById(office.id!!).get().temporarilyOffCellCert = true
    }

    postCellCertificateUpdate(
      listOf(cell1, cell2).associate {
        it.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 2)
      },
    )
    awaitUploadFinished()

    assertThat(wingZInactiveStatus()).isEqualTo(InactiveStatus.INACTIVE_MATCHING_CELL_CERT)
  }

  @Test
  fun `a cell left off the upload and certified at zero is no longer marked as temporarily inactive (MAPA-561)`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell2.getPathHierarchy()), false)
    postCellCertificateUpdate(
      listOf(cell1, cell2).associate {
        it.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 2)
      },
    )
    awaitUploadCount(finished = 1)
    deactivateWingZ()
    assertThat(wingZInactiveStatus()).isEqualTo(InactiveStatus.INACTIVE_TEMP)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 2)),
    )
    awaitUploadCount(finished = 2)

    assertThat(storedCellState(cell2.id!!).temporarilyOffCellCert).isFalse()
    assertThat(storedCellState(cell2.id!!).workingCapacity).isEqualTo(2)
    assertThat(wingZInactiveStatus()).isEqualTo(InactiveStatus.INACTIVE_MATCHING_CELL_CERT)
  }

  @Test
  fun `cells holding no working capacity do not change the status of a wing certified at zero (MAPA-561)`() {
    val listedCell = saveCellHoldingNoPrisoners("Z-2-031")
    val omittedCell = saveCellHoldingNoPrisoners("Z-2-032")
    deactivateWingZ()

    postCellCertificateUpdate(
      listOf(cell1, cell2).associate {
        it.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 2)
      } + (listedCell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 0)),
    )
    awaitUploadFinished()

    assertThat(storedCellState(listedCell.id!!).temporarilyOffCellCert).isFalse()
    assertThat(storedCellState(omittedCell.id!!).temporarilyOffCellCert).isTrue()
    assertThat(wingZInactiveStatus()).isEqualTo(InactiveStatus.INACTIVE_MATCHING_CELL_CERT)
  }

  @Test
  fun `an inactive cell certified at zero cannot be given a working capacity without approval (MAPA-561)`() {
    val cell = saveCellHoldingNoPrisoners("Z-2-031")
    deactivateWingZ()
    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 0)),
    )
    awaitUploadFinished()
    TransactionTemplate(transactionManager).executeWithoutResult {
      configurationRepository.findById("MDI").get().certificationApprovalRequired = true
    }

    webTestClient.put().uri("/locations/bulk/reactivate")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(
        jsonString(
          ReactivateLocationsRequest(
            locations = mapOf(
              cell.id!! to ReactivationDetail(capacity = CapacityDto(workingCapacity = 2, maxCapacity = 2, certifiedNormalAccommodation = 2)),
            ),
          ),
        ),
      )
      .exchange()
      .expectStatus().is4xxClientError

    assertThat(storedCellState(cell.id!!).workingCapacity).isEqualTo(0)
  }

  /** Marks the wing as temporarily inactive directly, which leaves the cells as they were before MAPA-561. */
  private fun deactivateWingZ() {
    TransactionTemplate(transactionManager).executeWithoutResult {
      repository.findById(wingZ.id!!).get().temporarilyDeactivate(
        deactivatedReason = DeactivatedReason.REFURBISHMENT,
        deactivatedDate = LocalDateTime.now(clock),
        shortTermDeactivation = true,
        linkedTransaction = linkedTransaction,
        userOrSystemInContext = EXPECTED_USERNAME,
      )
    }
  }

  private fun wingZInactiveStatus(): InactiveStatus? = TransactionTemplate(transactionManager).execute {
    (repository.findById(wingZ.id!!).get() as ResidentialLocation).getInactiveStatus()
  }

  private fun certifyInactiveCellB3001(workingCapacity: Int) {
    TransactionTemplate(transactionManager).executeWithoutResult {
      configurationRepository.findById("MDI").get().certificationApprovalRequired = true
    }
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(inactiveCellB3001.getPathHierarchy()), false)
    postCellCertificateUpdate(
      mapOf(
        inactiveCellB3001.getKey() to
          CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = workingCapacity, certifiedNormalAccommodation = 2),
      ),
      reasonForChange = "Reimported certificate",
    )
    awaitUploadFinished()

    with(currentCertificateFor(inactiveCellB3001)) {
      assertThat(maxCapacity).isEqualTo(2)
      assertThat(this.workingCapacity).isEqualTo(workingCapacity)
      assertThat(certifiedNormalAccommodation).isEqualTo(2)
    }
    withReloadedCell(inactiveCellB3001) {
      assertThat(isTemporarilyDeactivated()).isTrue()
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2)
    }
  }

  private fun putCapacity(cell: Cell, maxCapacity: Int, workingCapacity: Int, cna: Int, temporaryWorkingCapacityChange: Boolean) {
    webTestClient.put().uri("/locations/${cell.id}/capacity")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(
        jsonString(
          CapacityChangeRequest(
            maxCapacity = maxCapacity,
            workingCapacity = workingCapacity,
            certifiedNormalAccommodation = cna,
            temporaryWorkingCapacityChange = temporaryWorkingCapacityChange,
          ),
        ),
      )
      .exchange()
      .expectStatus().isOk
  }

  @Test
  fun `the report records each cell's specialist cell types and whether it was inactive when the import ran`() {
    val specialistCell = saveCellHoldingNoPrisoners("Z-2-014")
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(specialistCell.getPathHierarchy(), cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(
        specialistCell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 0),
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
      ),
    )
    awaitUploadFinished()

    val upload = webTestClient.get().uri("/locations/bulk/update-cell-certificate/upload/${cellCertificateUploadRepository.findAll().first().id}")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody(CellCertificateUploadDto::class.java)
      .returnResult().responseBody!!
    val rows = upload.locations!!.associateBy { it.locationKey }

    with(rows.getValue(specialistCell.getKey())) {
      assertThat(specialistCellTypes).containsExactly(SpecialistCellType.ACCESSIBLE_CELL)
      assertThat(inactive).isFalse()
      assertThat(deactivatedReason).isNull()
    }
    with(rows.getValue(cell1.getKey())) {
      assertThat(specialistCellTypes).isNull()
      assertThat(inactive).isFalse()
    }
    with(upload.locationsNotOnCertificate!!.first { it.locationKey == inactiveCellB3001.getKey() }) {
      assertThat(inactive).isTrue()
      assertThat(deactivatedReason).isEqualTo(DeactivatedReason.DAMAGED)
      assertThat(specialistCellTypes).containsExactly(SpecialistCellType.ACCESSIBLE_CELL)
    }
  }

  @Test
  fun `a cell inactive because its landing was deactivated is reported with the landing's reason`() {
    val cell = saveCellWithoutWorkingCapacity("Z-2-015", certifiedNormalAccommodation = 2)
    TransactionTemplate(transactionManager).executeWithoutResult {
      val landing = repository.findById(landingZ2.id!!).get()
      landing.temporarilyDeactivate(
        deactivatedReason = DeactivatedReason.OTHER,
        deactivationReasonDescription = "Roof repairs",
        deactivatedDate = LocalDateTime.now(clock),
        userOrSystemInContext = EXPECTED_USERNAME,
        linkedTransaction = linkedTransactionRepository.findById(linkedTransaction.transactionId!!).get(),
      )
      repository.save(landing)
    }
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(inactive).isTrue()
        assertThat(deactivatedReason).isEqualTo(DeactivatedReason.OTHER)
        assertThat(deactivationReasonDescription).isEqualTo("Roof repairs")
      }
    }
  }

  @Test
  fun `a temporarily deactivated cell is never raised, it is marked as off the cell certificate instead`() {
    val cell = saveCellWithoutWorkingCapacity("Z-2-013", status = LocationStatus.INACTIVE)
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 0)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      with(cellCertificateUploadRepository.findAll().first().locations.first()) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(workingCapacityMismatch).isFalse()
        // the report says why: the cell was inactive when the import ran
        assertThat(inactive).isTrue()
        assertThat(deactivatedReason).isEqualTo(DeactivatedReason.DAMAGED)
      }
    }

    withReloadedCell(cell) {
      assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(0)
      assertThat(isShortTermInactive()).isTrue()
    }
  }

  @Test
  fun `live cells omitted from the upload are listed and still carried onto the certificate at their current values`() {
    // cell2 and inactiveCellB3001 both exist on Residential locations but are left off this upload
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.notOnCertificateRecords).isEqualTo(2)
      assertThat(upload.locationsNotOnCertificate.map { it.locationKey })
        .containsExactlyInAnyOrder(cell2.getKey(), inactiveCellB3001.getKey())
      with(upload.locationsNotOnCertificate.first { it.locationKey == cell2.getKey() }) {
        assertThat(locationId).isEqualTo(cell2.id)
        assertThat(maxCapacity).isEqualTo(2)
        assertThat(workingCapacity).isEqualTo(2)
        assertThat(certifiedNormalAccommodation).isEqualTo(2)
        assertThat(inactive).isFalse()
        assertThat(deactivatedReason).isNull()
        assertThat(specialistCellTypes).isEqualTo("ACCESSIBLE_CELL")
      }
      with(upload.locationsNotOnCertificate.first { it.locationKey == inactiveCellB3001.getKey() }) {
        assertThat(inactive).isTrue()
        assertThat(deactivatedReason).isEqualTo(DeactivatedReason.DAMAGED)
        assertThat(specialistCellTypes).isEqualTo("ACCESSIBLE_CELL")
      }
      // the omitted cells did not have their own upload row, so they must not be counted as failures
      assertThat(upload.failedRecords).isEqualTo(0)
    }

    // the certificate still contains cell2 - unchanged and at its current values, nothing on this ticket
    // changes what is generated - only what is reported
    with(currentCertificateFor(cell2)) {
      assertThat(maxCapacity).isEqualTo(2)
      assertThat(workingCapacity).isEqualTo(2)
      assertThat(certifiedNormalAccommodation).isEqualTo(2)
    }
  }

  @Test
  fun `cells left off a later upload keep the values they are certified at`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell2.getPathHierarchy()), false)

    // first upload certifies cell2 at working capacity 1 while the cell keeps its own 2, and keeps the temporarily
    // inactive cell on the certificate at 2
    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        cell2.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2),
        inactiveCellB3001.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
      ),
    )
    awaitUploadCount(finished = 1)
    withReloadedCell(cell2) { assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2) }
    assertThat(currentCertificateFor(cell2).workingCapacity).isEqualTo(1)

    // second upload lists only cell1
    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadCount(finished = 2)

    // a file changes only what it lists: cell2 stays certified at 1, although the cell holds 2
    with(currentCertificateFor(cell2)) {
      assertThat(workingCapacity).isEqualTo(1)
      assertThat(maxCapacity).isEqualTo(2)
      assertThat(certifiedNormalAccommodation).isEqualTo(2)
    }
    assertThat(currentCertificateFor(inactiveCellB3001).workingCapacity).isEqualTo(2)

    // and the report discloses them at the values they were carried onto the certificate at
    TransactionTemplate(transactionManager).execute {
      val second = cellCertificateUploadRepository.findAll().maxBy { it.requestedDate.toString() + it.id }
      val omitted = second.locationsNotOnCertificate.associateBy { it.locationKey }
      assertThat(omitted.getValue(cell2.getKey()).workingCapacity).isEqualTo(1)
      assertThat(omitted.getValue(inactiveCellB3001.getKey()).workingCapacity).isEqualTo(2)

      // MAPA-400: both were on the current certificate, so they are carried forward rather than added
      assertThat(omitted.getValue(cell2.getKey()).onCurrentCertificate).isTrue()
      assertThat(omitted.getValue(inactiveCellB3001.getKey()).onCurrentCertificate).isTrue()
      assertThat(second.carriedForwardRecords).isEqualTo(second.locationsNotOnCertificate.count { it.onCurrentCertificate })
      assertThat(second.carriedForwardRecords).isGreaterThanOrEqualTo(2)

      // and the row for the cell in the file records what the current certificate held for it
      with(second.locations.single()) {
        assertThat(currentCertifiedMaxCapacity).isEqualTo(2)
        assertThat(currentCertifiedWorkingCapacity).isEqualTo(2)
        assertThat(currentCertifiedNormalAccommodation).isEqualTo(2)
      }
    }
  }

  @Test
  fun `a temporarily inactive cell on no certificate and left off the upload goes on at working capacity 0`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2)),
    )
    awaitUploadFinished()

    assertThat(currentCertificateFor(inactiveCellB3001).workingCapacity).isEqualTo(0)
    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      val omitted = upload.locationsNotOnCertificate.first { it.locationKey == inactiveCellB3001.getKey() }
      assertThat(omitted.workingCapacity).isEqualTo(0)
      // MAPA-400: with no current certificate, every cell not in the file is added and nothing is carried forward
      assertThat(omitted.onCurrentCertificate).isFalse()
      assertThat(upload.carriedForwardRecords).isZero()
      assertThat(upload.locations.single().currentCertifiedWorkingCapacity).isNull()
    }
  }

  @Test
  fun `a name with its leading zeros dropped points at the cell it meant, and nothing is applied`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    // "MDI-Z-1-2" is cell2 (MDI-Z-1-002) with its leading zeros dropped, and asks for a different working capacity
    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        "MDI-Z-1-2" to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 1, certifiedNormalAccommodation = 2),
        "MDI-Z-1-999" to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      val rows = upload.locations.associateBy { it.locationKey }
      with(rows.getValue("MDI-Z-1-2")) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.FAILED)
        assertThat(suggestedLocationKey).isEqualTo(cell2.getKey())
      }
      // a name that matches nothing gets no suggestion
      assertThat(rows.getValue("MDI-Z-1-999").suggestedLocationKey).isNull()
      assertThat(upload.locationsNotOnCertificate.first { it.locationKey == cell2.getKey() }.uploadedAsKey).isEqualTo("MDI-Z-1-2")
    }

    // the suggestion is not applied: cell2 goes on at the values it holds, not the mistyped row's
    withReloadedCell(cell2) { assertThat(getCurrentlyHeldWorkingCapacity()).isEqualTo(2) }
    assertThat(currentCertificateFor(cell2).workingCapacity).isEqualTo(2)
  }

  @Test
  fun `no suggestion is made when two failed names could mean the same cell`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        "MDI-Z-1-2" to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        "MDI-Z-1-02" to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.locations.filter { it.status == CellCertificateUploadLocationStatus.FAILED }).hasSize(2)
        .allMatch { it.suggestedLocationKey == null }
      assertThat(upload.locationsNotOnCertificate.first { it.locationKey == cell2.getKey() }.uploadedAsKey).isNull()
    }
  }

  @Test
  fun `a converted cell listed with no capacity is not flagged`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)
    val office = saveConvertedCell("Z-2-020", ConvertedCellType.OFFICE)

    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        office.getKey() to CellCapacityUpdateDetail(maxCapacity = 0, workingCapacity = 0, certifiedNormalAccommodation = 0),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      with(upload.locations.first { it.locationKey == office.getKey() }) {
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.SKIPPED)
        assertThat(hasDiscrepancy()).isFalse()
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.NO_CHANGES_REQUIRED_MESSAGE)
        assertThat(convertedCellType).isEqualTo("Office")
      }
      assertThat(upload.discrepancyRecords).isZero()
    }
    with(currentCertificateFor(office)) {
      assertThat(maxCapacity).isEqualTo(0)
      assertThat(workingCapacity).isEqualTo(0)
      assertThat(certifiedNormalAccommodation).isEqualTo(0)
    }
  }

  @Test
  fun `a converted cell given a capacity is flagged, changes nothing but its cell mark, and is certified at 0`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)
    val office = saveConvertedCell("Z-2-021", ConvertedCellType.OFFICE)
    purgeDomainEvents()

    postCellCertificateUpdate(
      mapOf(
        office.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2, cellMark = "Z2-NEW"),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      with(upload.locations.single()) {
        // the cell mark was applied, so the row is processed - but no capacity was
        assertThat(status).isEqualTo(CellCertificateUploadLocationStatus.PROCESSED)
        assertThat(maxCapacityMismatch).isTrue()
        assertThat(workingCapacityMismatch).isTrue()
        assertThat(certifiedNormalAccommodationMismatch).isTrue()
        assertThat(appliedMaxCapacity).isEqualTo(0)
        assertThat(appliedWorkingCapacity).isEqualTo(0)
        assertThat(message).isEqualTo(CellCertificateUploadProcessingService.convertedCellMessage("Office"))
      }
      assertThat(upload.discrepancyRecords).isEqualTo(1)
    }

    withReloadedCell(office) {
      assertThat(capacity).isNull()
      assertThat(getDoorCellMark()).isEqualTo("Z2-NEW")
    }
    with(currentCertificateFor(office)) {
      assertThat(maxCapacity).isEqualTo(0)
      assertThat(workingCapacity).isEqualTo(0)
      assertThat(certifiedNormalAccommodation).isEqualTo(0)
    }
    // no capacity changed, so no location-amended event
    org.awaitility.Awaitility.await().during(java.time.Duration.ofSeconds(2)).atMost(java.time.Duration.ofSeconds(5))
      .until { getNumberOfMessagesCurrentlyOnQueue() == 0 }
  }

  /** A cell converted to another use the way the service does it: its capacity removed and its certification taken off. */
  private fun saveConvertedCell(pathHierarchy: String, type: ConvertedCellType): Cell {
    val cell = repository.save(buildCell(pathHierarchy = pathHierarchy, linkedTransaction = linkedTransaction))
    repository.save(landingZ2.addChildLocation(cell))
    cell.convertToNonResidentialCell(type, null, EXPECTED_USERNAME, clock, linkedTransaction)
    return repository.save(cell) as Cell
  }

  private fun awaitUploadCount(finished: Int) {
    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().count { it.status == CellCertificateUploadStatus.FINISHED }).isEqualTo(finished)
    }
  }

  @Test
  fun `an upload covering every certifiable cell reports no omissions`() {
    prisonerSearchMockServer.stubSearchByLocations("MDI", listOf(cell1.getPathHierarchy()), false)

    postCellCertificateUpdate(
      mapOf(
        cell1.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        cell2.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
        inactiveCellB3001.getKey() to CellCapacityUpdateDetail(maxCapacity = 2, workingCapacity = 2, certifiedNormalAccommodation = 2),
      ),
    )
    awaitUploadFinished()

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findAll().first()
      assertThat(upload.notOnCertificateRecords).isEqualTo(0)
      assertThat(upload.locationsNotOnCertificate).isEmpty()
    }
  }

  /**
   * A cell that already holds no-one, mirroring the toilets, stores and offices prisons list on their cell
   * certificate spreadsheet with a max capacity of 0.
   */
  private fun saveCellHoldingNoPrisoners(pathHierarchy: String): Cell {
    val cell = repository.save(
      buildCell(
        pathHierarchy = pathHierarchy,
        capacity = Capacity(maxCapacity = 2, workingCapacity = 0, certifiedNormalAccommodation = 0),
        specialistCellType = SpecialistCellType.ACCESSIBLE_CELL,
        accommodationType = AccommodationType.CARE_AND_SEPARATION,
        linkedTransaction = linkedTransaction,
      ),
    )
    repository.save(landingZ2.addChildLocation(cell))
    return cell
  }

  /**
   * The shape a prison migrating off NOMIS arrives in: an ordinary normal accommodation cell with no
   * specialist cell type that has never held a working capacity, because NOMIS never recorded one.
   */
  private fun saveCellWithoutWorkingCapacity(
    pathHierarchy: String,
    certifiedNormalAccommodation: Int = 0,
    status: LocationStatus = LocationStatus.ACTIVE,
  ): Cell {
    val cell = repository.save(
      buildCell(
        pathHierarchy = pathHierarchy,
        status = status,
        capacity = Capacity(
          maxCapacity = 2,
          workingCapacity = 0,
          certifiedNormalAccommodation = certifiedNormalAccommodation,
        ),
        linkedTransaction = linkedTransaction,
      ),
    )
    repository.save(landingZ2.addChildLocation(cell))
    return cell
  }

  /** A cell's capacity is a lazy association, so re-reading it needs an open session. */
  private fun withReloadedCell(cell: Cell, assertions: Cell.() -> Unit) {
    TransactionTemplate(transactionManager).executeWithoutResult {
      cellRepository.findById(cell.id!!).get().assertions()
    }
  }

  private fun withReloadedCell1(assertions: Cell.() -> Unit) = withReloadedCell(cell1, assertions)

  private fun awaitUploadFinished() {
    await untilAsserted {
      assertThat(cellCertificateUploadRepository.findAll().firstOrNull()?.status).isEqualTo(CellCertificateUploadStatus.FINISHED)
    }
  }

  private fun currentCertificateFor(cell: Cell) = cellCertificateRepository.findByPrisonIdAndCurrentIsTrue(cell.prisonId)!!
    .findLocationInCertificate(cell.getPathHierarchy())!!

  private fun postCellCertificateUpdate(locations: Map<String, CellCapacityUpdateDetail>, reasonForChange: String? = null) {
    webTestClient.post().uri("/locations/bulk/update-cell-certificate/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(jsonString(UpdateCapacityRequest(locations = locations, reasonForChange = reasonForChange)))
      .exchange()
      .expectStatus().isAccepted
  }

  @Test
  fun `running counts are incremented atomically per row`() {
    val uploadId = TransactionTemplate(transactionManager).execute {
      cellCertificateUploadRepository.save(
        CellCertificateUpload(
          prisonId = "MDI",
          requestedBy = "TEST_USER",
          requestedDate = LocalDateTime.now(),
          totalRecords = 4,
        ),
      ).id!!
    }

    // each increment mirrors what processRow commits as a row completes - visible to a GET refresh mid-upload
    TransactionTemplate(transactionManager).execute {
      cellCertificateUploadRepository.incrementProcessedRecords(uploadId)
      cellCertificateUploadRepository.incrementProcessedRecords(uploadId)
      cellCertificateUploadRepository.incrementSkippedRecords(uploadId)
      cellCertificateUploadRepository.incrementFailedRecords(uploadId)
    }

    TransactionTemplate(transactionManager).execute {
      val upload = cellCertificateUploadRepository.findById(uploadId).get()
      assertThat(upload.processedRecords).isEqualTo(2)
      assertThat(upload.skippedRecords).isEqualTo(1)
      assertThat(upload.failedRecords).isEqualTo(1)
    }
  }
}
