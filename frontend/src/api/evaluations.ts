import { api } from './http';
import type { Signature } from './types';

/** A product, test and storage condition with approved results to evaluate. */
export interface EvaluationChoice {
  productId: string;
  productCode: string;
  productName: string;
  testMethodId: string;
  testCode: string;
  testName: string;
  conditionCode: string;
  conditionLabel: string;
  studies: number;
  results: number;
}

export interface StudyData {
  studyId: string;
  studyCode: string;
  lotNumber: string;
  siteCode: string;
  lowerLimit: number | null;
  upperLimit: number | null;
  unit: string | null;
  points: { time: number; value: number; label: string }[];
}

export type Storage = 'ROOM_TEMPERATURE' | 'REFRIGERATED' | 'FROZEN';

export interface RunInput {
  productId: string;
  testMethodId: string;
  conditionCode: string;
  studyIds: string[];
  mode: 'Q1E' | 'ESTAR';
  title?: string;
  storage?: Storage;
  acceleratedSignificantChange?: boolean;
  intermediateSignificantChange?: boolean | null;
  longTermLittleChange?: boolean;
  statisticalAnalysis?: boolean;
}

export interface EvaluationSummary {
  id: string;
  title: string;
  type: string;
  algorithm: string;
  parityMode: boolean;
  status: 'COMPLETED' | 'FAILED' | 'SIGNED' | 'SUPERSEDED';
  productCode: string | null;
  testName: string | null;
  conditionCode: string | null;
  lots: string;
  createdAt: string;
  createdBy: string;
  signedBy: string | null;
}

export interface EvaluationIssue {
  code: string;
  message: string;
  field?: string | null;
}

export interface EvaluationDetails {
  id: string;
  version: number;
  title: string;
  type: string;
  algorithm: string;
  algorithmVersion: string;
  parityMode: boolean;
  status: EvaluationSummary['status'];
  productCode: string | null;
  productName: string | null;
  testName: string | null;
  conditionCode: string | null;
  studies: { studyId: string; studyCode: string; lotNumber: string }[];
  /** the input snapshot sent to the engine (ArrheniQ canonical JSON) */
  input: Record<string, unknown>;
  inputHash: string;
  /** the engine's output (shape depends on the algorithm) */
  output: Record<string, unknown> | null;
  outputHash: string | null;
  errors: EvaluationIssue[] | null;
  createdAt: string;
  createdBy: string;
  signatures: Signature[];
  canSign: boolean;
}

export interface EngineStatus {
  available: boolean;
  algorithms: { id: string; version: string; title: string }[];
  message: string;
}

export const evaluationKeys = {
  all: ['evaluations'] as const,
  list: ['evaluations', 'list'] as const,
  engine: ['evaluations', 'engine'] as const,
  choices: ['evaluations', 'choices'] as const,
  data: (productId: string, testMethodId: string, condition: string) =>
    ['evaluations', 'data', productId, testMethodId, condition] as const,
  one: (id: string) => ['evaluations', 'one', id] as const,
};

export const evaluationsApi = {
  engine: () => api<EngineStatus>('GET', '/api/v1/evaluations/engine'),
  choices: () => api<EvaluationChoice[]>('GET', '/api/v1/evaluations/choices'),
  data: (productId: string, testMethodId: string, conditionCode: string) =>
    api<StudyData[]>(
      'GET',
      `/api/v1/evaluations/data?productId=${productId}&testMethodId=${testMethodId}&conditionCode=${encodeURIComponent(conditionCode)}`,
    ),
  run: (input: RunInput) => api<EvaluationDetails>('POST', '/api/v1/evaluations', input),
  list: () => api<EvaluationSummary[]>('GET', '/api/v1/evaluations'),
  get: (id: string) => api<EvaluationDetails>('GET', `/api/v1/evaluations/${id}`),
  sign: (id: string, expectedVersion: number, comment?: string) =>
    api<EvaluationDetails>('POST', `/api/v1/evaluations/${id}/sign`, { expectedVersion, comment }),
};
