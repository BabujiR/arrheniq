/** Mirrors the backend response records (kernel.security.MeController, masterdata.*, kernel.esign.Signature). */

export interface SiteRef {
  id: string;
  code: string;
  name: string;
  timeZone: string;
}

export interface Me {
  userId: string;
  username: string;
  displayName: string;
  tenant: string;
  permissions: string[];
  allSites: boolean;
  siteIds: string[];
  sites: SiteRef[];
  idleLockSeconds: number;
}

export type ResultsFormat = 'NUMERIC' | 'TEXT';

export interface TestMethodInput {
  code: string;
  name: string;
  methodReference?: string | null;
  labNumber?: string | null;
  resultsFormat: ResultsFormat;
  unitCode?: string | null;
  replicates?: number | null;
  decimals?: number | null;
  defaultLowerLimit?: number | null;
  defaultUpperLimit?: number | null;
  defaultTextLimit?: string | null;
  defaultAlertLower?: number | null;
  defaultAlertUpper?: number | null;
  defaultVarianceLowerPct?: number | null;
  defaultVarianceUpperPct?: number | null;
  trendable?: boolean | null;
}

export interface TestMethod extends Required<Omit<TestMethodInput, 'trendable' | 'replicates'>> {
  id: string;
  version: number;
  replicates: number;
  trendable: boolean;
  status: 'ACTIVE' | 'RETIRED';
  createdAt: string;
  updatedAt: string | null;
}

export type ProductType = 'DRUG_SUBSTANCE' | 'DRUG_PRODUCT' | 'BIOLOGIC_DS' | 'BIOLOGIC_DP' | 'EXCIPIENT' | 'OTHER';
export type ExpirationStatus = 'ESTABLISHED' | 'TO_BE_DETERMINED' | 'NOT_APPLICABLE';
export type ExpirationUnit = 'DAY' | 'WEEK' | 'MONTH';
export type ProductStatus = 'DRAFT' | 'IN_REVIEW' | 'APPROVED' | 'RETIRED';

export interface ProductInput {
  siteId: string;
  code: string;
  name: string;
  description?: string | null;
  productType: ProductType;
  dosageForm?: string | null;
  strength?: string | null;
  expirationStatus: ExpirationStatus;
  expirationValue?: number | null;
  expirationUnit?: ExpirationUnit | null;
  controlledSubstance: boolean;
}

export interface Product {
  id: string;
  version: number;
  siteId: string;
  code: string;
  name: string;
  description: string | null;
  productType: ProductType;
  dosageForm: string | null;
  strength: string | null;
  expirationStatus: ExpirationStatus;
  expirationValue: number | null;
  expirationUnit: ExpirationUnit | null;
  controlledSubstance: boolean;
  status: ProductStatus;
  createdBy: string | null;
  updatedBy: string | null;
  createdAt: string;
  updatedAt: string | null;
}

export interface Signature {
  id: string;
  meaning: string;
  signerUserId: string;
  signerName: string;
  signedAt: string;
  recordVersion: number;
  status: 'VALID' | 'SUPERSEDED' | 'REVOKED';
  comment: string | null;
}

/** Where an approval stands (backend ApprovalService.Progress; tenant setting approval.<kind>). */
export interface ApprovalProgress {
  level: 'NONE' | 'SINGLE' | 'DOUBLE';
  required: number;
  collected: number;
}

export interface ProductDetails {
  product: Product;
  signatures: Signature[];
  approval: ApprovalProgress;
}

/** A controlled list (backend masterdata.Dictionary; URS-MD-006). */
export interface Dictionary {
  id: string;
  code: string;
  name: string;
  category: 'STABILITY' | 'PACKAGING' | 'RESULTS' | 'ORGANISATION' | 'SYSTEM';
  systemManaged: boolean;
  activeValues: number;
  retiredValues: number;
}

export type AttributeValue = string | number | boolean;

export interface DictionaryValue {
  id: string;
  version: number;
  dictionaryCode: string;
  code: string;
  label: string;
  description: string | null;
  sortOrder: number;
  siteId: string | null;
  attributes: Record<string, AttributeValue>;
  status: 'ACTIVE' | 'RETIRED';
  /** shipped with ArrheniQ (e.g. ICH conditions): retire only */
  fromCatalog: boolean;
  /** referenced by a record: retire only */
  inUse: boolean;
  createdAt: string;
  updatedAt: string | null;
}

export interface DictionaryValueInput {
  code?: string;
  label?: string;
  description?: string | null;
  sortOrder?: number;
  siteId?: string | null;
  attributes?: Record<string, AttributeValue>;
}

/** ICH time-point template (backend masterdata.ProtocolTemplate; URS-MD-007). */
export interface ProtocolTemplate {
  code: string;
  name: string;
  studyType: string;
  conditionCode: string;
  conditionLabel: string;
  timepointUnit: 'DAY' | 'WEEK' | 'MONTH';
  timepoints: number[];
  source: string;
  note: string;
}

/** A specification in lists (backend masterdata.SpecificationSummary; URS-MD-003/004). */
export interface SpecificationSummary {
  id: string;
  specNumber: string;
  title: string;
  productId: string;
  productCode: string;
  productName: string;
  siteId: string;
  effectiveVersionNo: number | null;
  effectiveFrom: string | null;
  openVersionId: string | null;
  openVersionNo: number | null;
  openStatus: 'DRAFT' | 'IN_REVIEW' | null;
  /** the effective version a study refers to */
  effectiveVersionId: string | null;
}

export type SpecVersionStatus = 'DRAFT' | 'IN_REVIEW' | 'EFFECTIVE' | 'SUPERSEDED' | 'RETIRED';

export interface SpecVersionSummary {
  id: string;
  versionNo: number;
  status: SpecVersionStatus;
  effectiveFrom: string | null;
  changeSummary: string | null;
  testCount: number;
  createdAt: string;
  updatedAt: string | null;
}

export interface SpecificationDetails {
  specification: SpecificationSummary;
  versions: SpecVersionSummary[];
}

export interface SpecTest {
  testMethodId: string;
  testCode: string;
  testStatus: 'ACTIVE' | 'RETIRED';
  sortOrder: number;
  displayName: string;
  resultsFormat: ResultsFormat;
  unitCode: string | null;
  replicates: number;
  decimals: number | null;
  lowerLimit: number | null;
  upperLimit: number | null;
  textLimit: string | null;
  alertLower: number | null;
  alertUpper: number | null;
  trendable: boolean;
  /** OOT when a result falls / rises by at least this % against the previous time point (null: library default) */
  varianceLowerPct: number | null;
  varianceUpperPct: number | null;
  /** each replicate must lie within these (null: none) */
  replicateLower: number | null;
  replicateUpper: number | null;
}

export interface SpecTestInput {
  testMethodId: string;
  displayName?: string | null;
  unitCode?: string | null;
  replicates?: number | null;
  decimals?: number | null;
  lowerLimit?: number | null;
  upperLimit?: number | null;
  textLimit?: string | null;
  alertLower?: number | null;
  alertUpper?: number | null;
  trendable?: boolean | null;
  varianceLowerPct?: number | null;
  varianceUpperPct?: number | null;
  replicateLower?: number | null;
  replicateUpper?: number | null;
}

export interface SpecVersionDetails {
  id: string;
  version: number;
  specification: SpecificationSummary;
  versionNo: number;
  status: SpecVersionStatus;
  effectiveFrom: string | null;
  changeSummary: string | null;
  tests: SpecTest[];
  previousVersionId: string | null;
  signatures: Signature[];
  approval: ApprovalProgress;
  createdAt: string;
  updatedAt: string | null;
}

/** Protocols (backend masterdata.Protocol*; URS-PRO-001/002/003/005/007). */
export type StudyType =
  | 'LONG_TERM'
  | 'INTERMEDIATE'
  | 'ACCELERATED'
  | 'STRESS'
  | 'PHOTOSTABILITY'
  | 'IN_USE'
  | 'EXCURSION'
  | 'COMMITMENT'
  | 'ANNUAL'
  | 'OTHER';
export type TimeUnit = 'DAY' | 'WEEK' | 'MONTH';
export type ProtocolVersionStatus = 'DRAFT' | 'IN_REVIEW' | 'APPROVED' | 'SUPERSEDED' | 'RETIRED';

export interface ProtocolSummary {
  id: string;
  protocolNumber: string;
  name: string;
  productId: string;
  productCode: string;
  productName: string;
  siteId: string;
  approvedVersionNo: number | null;
  approvedFrom: string | null;
  studyType: StudyType | null;
  conditionCode: string | null;
  openVersionId: string | null;
  openVersionNo: number | null;
  openStatus: 'DRAFT' | 'IN_REVIEW' | null;
  /** the approved version a study refers to */
  approvedVersionId: string | null;
}

export interface ProtocolVersionSummary {
  id: string;
  versionNo: number;
  status: ProtocolVersionStatus;
  studyType: StudyType;
  conditionCode: string | null;
  effectiveFrom: string | null;
  changeSummary: string | null;
  timepointCount: number;
  testCount: number;
  createdAt: string;
  updatedAt: string | null;
}

export interface ProtocolDetails {
  protocol: ProtocolSummary;
  versions: ProtocolVersionSummary[];
}

export interface TimePoint {
  value: number;
  unit: TimeUnit;
  label: string;
  unitsPlanned: number;
}

export interface ProtocolTest {
  testMethodId: string;
  testCode: string;
  testName: string;
  testStatus: 'ACTIVE' | 'RETIRED';
  resultsFormat: ResultsFormat;
  /** indexes into timepoints */
  at: number[];
}

export interface ProtocolContent {
  studyType: StudyType;
  conditionCode: string | null;
  reserveUnits: number;
  fillUnitCode: string | null;
  changeSummary: string | null;
  timepoints: TimePoint[];
  tests: ProtocolTest[];
}

export interface ProtocolVersionDetails {
  id: string;
  version: number;
  protocol: ProtocolSummary;
  versionNo: number;
  status: ProtocolVersionStatus;
  effectiveFrom: string | null;
  content: ProtocolContent;
  conditionLabel: string | null;
  totalUnits: number;
  warnings: string[];
  previousVersionId: string | null;
  signatures: Signature[];
  approval: ApprovalProgress;
  createdAt: string;
  updatedAt: string | null;
}

// ---------------------------------------------------------------- studies (S2.2)

export type StudyStatus = 'DRAFT' | 'IN_REVIEW' | 'APPROVED' | 'COMPLETED' | 'TERMINATED';

export interface StudySummary {
  id: string;
  studyCode: string;
  studyGroupId: string | null;
  siteId: string;
  productId: string;
  productCode: string;
  productName: string;
  lotNumber: string;
  conditionCode: string;
  conditionLabel: string;
  protocolId: string;
  protocolNumber: string;
  protocolVersionId: string;
  protocolVersionNo: number;
  studyType: StudyType | null;
  specVersionId: string;
  specNumber: string;
  specVersionNo: number;
  onStabilityDate: string;
  status: StudyStatus;
  nextPullDate: string | null;
  /** pulls whose window has passed without a pull (site calendar date) */
  overdueCount: number;
}

export interface StudyDetails {
  study: StudySummary;
  version: number;
  manufactureDate: string | null;
  expiryDate: string | null;
  reasonCode: string;
  reasonLabel: string;
  studyLengthCode: string;
  studyLengthLabel: string;
  storageLocationCode: string;
  storageLocationLabel: string;
  proprietaryStudyId: string | null;
  notes: string | null;
  unitsPlaced: number;
  reserveUnits: number;
  fillUnitCode: string | null;
  scheduleAlgorithm: string | null;
  approvedAt: string | null;
  siblings: { id: string; studyCode: string; conditionCode: string; conditionLabel: string; status: StudyStatus }[];
  signatures: Signature[];
  approval: ApprovalProgress;
  createdAt: string;
  updatedAt: string | null;
  /** URS-STU-007: pastPullDates is filled for studies not yet approved; non-empty means attestation is needed */
  backEntry: { attested: boolean; reason: string | null; attestedBy: string | null; attestedAt: string | null; pastPullDates: string[] };
  termination: { reason: string; at: string } | null;
  /** when the last time point settled (status COMPLETED) */
  completion: { at: string; by: string | null } | null;
}

export type PullState = 'UPCOMING' | 'DUE' | 'OVERDUE' | 'BACK_ENTRY' | 'PULLED' | 'IN_TESTING' | 'COMPLETED' | 'TERMINATED' | 'CANCELLED';

export interface StudyTimepoint {
  id: string;
  version: number;
  seq: number;
  label: string;
  value: number;
  unit: TimeUnit;
  calculatedDate: string;
  pullDate: string;
  /** e.g. SUNDAY_TO_PREVIOUS_WORKDAY, or MANUAL after a change by hand */
  ruleApplied: string | null;
  windowFrom: string;
  windowTo: string;
  unitsPlanned: number;
  status: 'SCHEDULED' | 'PULLED' | 'IN_TESTING' | 'COMPLETED' | 'TERMINATED' | 'CANCELLED';
  /** where the pull stands today (site calendar date) */
  state: PullState;
  /** reason of the last manual change or the cancellation */
  statusReason: string | null;
  /** false for a time point added to this study only */
  fromProtocol: boolean;
  /** already past when the study was entered (attested back-entry) */
  backEntered: boolean;
  /** once pulled: the site calendar date, by whom, and EARLY/LATE when outside the window */
  pulledOn: string | null;
  pulledBy: string | null;
  pulledOutOfWindow: 'EARLY' | 'LATE' | null;
}

export interface StudySchedule {
  studyId: string;
  algorithm: string | null;
  /** today at the study's site */
  today: string;
  timepoints: StudyTimepoint[];
}

/** One site's scheduling settings (GET /api/v1/scheduling-settings). */
export interface SiteScheduling {
  siteId: string;
  siteCode: string;
  siteName: string;
  timeZone: string;
  version: number;
  saturdayRule: 'LEAVE' | 'MOVE_BEFORE' | 'MOVE_AFTER';
  sundayRule: 'LEAVE' | 'MOVE_BEFORE' | 'MOVE_AFTER';
  holidayRule: 'LEAVE' | 'MOVE_BEFORE' | 'MOVE_AFTER';
  pullWindowDays: number;
  holidays: string[];
  /** setting keys the site sets itself; the others are tenant defaults */
  siteOverrides: string[];
}

export interface StudyLoginInput {
  productId: string;
  specVersionId: string;
  lotNumber: string;
  manufactureDate: string | null;
  expiryDate: string | null;
  onStabilityDate: string;
  reasonCode: string | null;
  studyLengthCode: string | null;
  proprietaryStudyId: string | null;
  notes: string | null;
  conditions: { protocolVersionId: string; storageLocationCode: string | null }[];
  /** the study this login was copied from (recorded in the audit trail) */
  copiedFromStudyId: string | null;
}

export interface StudyUpdateInput {
  lotNumber: string;
  manufactureDate: string | null;
  expiryDate: string | null;
  onStabilityDate: string;
  reasonCode: string;
  studyLengthCode: string;
  storageLocationCode: string;
  proprietaryStudyId: string | null;
  notes: string | null;
}

// ---------------------------------------------------------------- specification impact (S2.5)

export type ChangeDirection = 'TIGHTER' | 'WIDER' | 'CHANGED';

/** GET /api/v1/spec-versions/{id}/impact (URS-MD-005) */
export interface SpecImpact {
  specVersionId: string;
  versionNo: number;
  status: string;
  comparedWithVersionId: string | null;
  comparedWithVersionNo: number | null;
  changes: {
    testCode: string;
    testName: string;
    kind: 'ADDED' | 'REMOVED' | 'CHANGED';
    direction: ChangeDirection;
    fields: { field: string; before: string | null; after: string | null; direction: ChangeDirection }[];
  }[];
  studiesVisible: boolean;
  studies: {
    id: string;
    studyCode: string;
    lotNumber: string;
    conditionCode: string;
    status: StudyStatus;
    specVersionNo: number;
    nextPullDate: string | null;
    consequence: 'LOG_IN_AGAIN' | 'KEEPS_ITS_VERSION';
  }[];
}


/** One pull on the work list (GET /api/v1/pulls, URS-SCH-005). */
export interface PullItem {
  timepointId: string;
  /** the time point's version, for recording the pull */
  version: number;
  studyId: string;
  studyCode: string;
  siteId: string;
  siteCode: string;
  productCode: string;
  productName: string;
  lotNumber: string;
  conditionLabel: string;
  storageLocationCode: string;
  storageLocationLabel: string;
  label: string;
  pullDate: string;
  windowFrom: string;
  windowTo: string;
  unitsPlanned: number;
  state: PullState;
  ruleApplied: string | null;
  /** the site's calendar date now */
  siteToday: string;
}

/** Pulls in a date range plus every overdue pull, and the site holidays in the range. */
export interface PullCalendar {
  from: string;
  to: string;
  pulls: PullItem[];
  holidays: { siteId: string; siteCode: string; date: string }[];
}

export type InventoryEntryType = 'PLACE' | 'PULL' | 'EXTRA_PULL' | 'DESTROY' | 'REVERSAL' | 'ADJUST' | 'TRANSFER_TO_RESERVE';

/** A study's units (GET /api/v1/studies/{id}/inventory, URS-INV-001). */
export interface StudyInventory {
  studyId: string;
  fillUnitCode: string | null;
  balance: {
    placed: number;
    pulled: number;
    extraPulled: number;
    destroyed: number;
    remaining: number;
    reserveUnits: number;
    reserveAvailable: number;
    /** units planned for the time points not pulled yet */
    stillNeeded: number;
    /** units still needed that the stock left for testing can't cover */
    shortfall: number;
  };
  timepoints: {
    timepointId: string;
    label: string;
    pullDate: string;
    status: string;
    unitsPlanned: number;
    unitsPulled: number;
    extraPulled: number;
  }[];
  /** the ledger, oldest first; quantity is signed (+ in, − out) */
  entries: {
    id: string;
    type: InventoryEntryType;
    quantity: number;
    performedOn: string;
    performedBy: string;
    witness: string | null;
    timepointId: string | null;
    timepointLabel: string | null;
    comment: string | null;
    method: string | null;
    scannedLabel: string | null;
    reversesEntryId: string | null;
    reversedBy: string | null;
    recordedAt: string;
    /** destruction: the named witness, and the two e-signatures (URS-INV-006) */
    witnessUserId: string | null;
    performerSignature: { name: string; signedAt: string } | null;
    witnessSignature: { name: string; signedAt: string } | null;
  }[];
}

/** Someone who can witness a destruction. */
export interface DestructionWitness {
  userId: string;
  name: string;
}

/** A destruction waiting for the current user's witness signature. */
export interface AwaitingWitness {
  entryId: string;
  studyId: string;
  studyCode: string;
  productCode: string;
  lotNumber: string;
  units: number;
  destroyedOn: string;
  method: string;
  destroyedBy: string;
}

/** One pull to record (POST /api/v1/pulls/record). */
export interface PullRecordItem {
  timepointId: string;
  expectedVersion: number;
  units?: number;
  scannedLabel?: string;
}

/** What was recorded for one time point. */
export interface RecordedPull {
  timepointId: string;
  studyId: string;
  studyCode: string;
  label: string;
  units: number;
  outOfWindow: 'EARLY' | 'LATE' | null;
  ledgerEntryId: string;
}

/** Labels of a study (GET /api/v1/studies/{id}/labels, URS-LBL-002/003/004). */
export interface LabelOptions {
  templates: { code: string; name: string; symbology: string }[];
  timepoints: {
    seq: number;
    label: string;
    pullDate: string;
    unitsPlanned: number;
    status: string;
    barcode: string;
    /** labels printed so far for this barcode */
    printed: number;
  }[];
  jobs: {
    id: string;
    printedAt: string;
    printedBy: string;
    templateCode: string;
    format: LabelFormat;
    labelCount: number;
    reprint: boolean;
    reason: string | null;
    barcodes: string[];
    sha256: string;
  }[];
  /** labels.required_for_study_approval */
  requiredForApproval: boolean;
  /** true before approval: the time points are the protocol's planned ones */
  planned: boolean;
}

export type LabelFormat = 'PDF_LABELS' | 'PDF_SHEET' | 'ZPL';
