export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T;
}

export interface PaginatedResponse<T> {
  list: T[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

export interface AuthResponse {
  userId: string;
  email: string;
  accessToken: string;
  expiresIn: number;
}

export interface Profile {
  userId: string;
  fullName: string | null;
  avatarUrl: string | null;
  phone: string | null;
  targetPosition: string | null;
  preferredLocation: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface UpdateProfileRequest {
  fullName: string;
  phone: string;
  targetPosition: string;
  preferredLocation: string;
}

export interface UpdateAvatarRequest {
  avatarUrl: string;
}

export interface LoginRequest {
  email: string;
  password: string;
  captchaToken?: string;
}

export interface RegisterRequest {
  email: string;
  password: string;
  verificationCode?: string;
  captchaToken?: string;
}

export interface SendVerificationCodeRequest {
  email: string;
  captchaToken?: string;
}

export interface LoginByGoogleRequest {
  idToken: string;
  captchaToken?: string;
}

export interface VersionSummary {
  versionId: string;
  status: 'ACTIVE' | 'ARCHIVED';
  parseStatus: 'PENDING' | 'PARSING' | 'COMPLETED' | 'FAILED' | 'NOT_APPLICABLE';
  parseErrorMessage?: string | null;
  createdAt: string;
  exists: boolean;
}

export interface ResumeGroup {
  groupId: string;
  title: string;
  isDefault: boolean;
  createdAt: string;
  updatedAt: string;
  originalVersion: VersionSummary | null;
  convertedVersion: VersionSummary | null;
  aiOptimizedVersion: VersionSummary | null;
}

export interface ResumeVersion {
  versionId: string;
  groupId: string;
  versionType: 'ORIGINAL' | 'CONVERTED' | 'AI_OPTIMIZED';
  status: 'ACTIVE' | 'ARCHIVED';
  parseStatus: 'PENDING' | 'PARSING' | 'COMPLETED' | 'FAILED' | 'NOT_APPLICABLE';
  parseErrorMessage?: string | null;
  originalFileName: string;
  fileType: string;
  fileSize: number;
  content: string | null;
  editable: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface ResumeUploadResponse {
  groupId: string;
  originalVersionId: string;
  title: string;
  createdAt: string;
}

export interface ResumeEditRequest {
  content: string;
}

export interface ParsedJobContent {
  title: string;
  company: string;
  salary: string;
  location: string;
  description: string;
  requirements: string[];
}

export interface Job {
  id: string;
  userId: string;
  originalUrl: string;
  status: 'PENDING' | 'SCRAPING' | 'PARSING' | 'COMPLETED' | 'FAILED';
  parsedContent: ParsedJobContent | null;
  errorMessage: string | null;
  createdAt?: string;
}

export interface MatchFactors {
  skillMatch: number;
  experienceMatch: number;
  locationMatch: number;
}

export interface MatchItem {
  jobId: string;
  title: string;
  company: string;
  matchScore: number;
  matchFactors: MatchFactors;
  description: string;
  matchReason?: string;
}

export interface JobMatchRequest {
  resumeVersionId: string;
  query?: string;
  topK?: number;
  filters?: Record<string, string>;
}

export interface JobMatchResponse {
  matchId: string;
  status: 'PROCESSING' | 'COMPLETED' | 'FAILED';
  matches: MatchItem[];
  total: number;
  recallTime: number;
  rankTime: number;
}

export interface JobMatchHistoryResponse {
  matchId: string;
  userId: string;
  resumeVersionId: string;
  query: string;
  status: 'PROCESSING' | 'COMPLETED' | 'FAILED';
  matches: MatchItem[];
  total: number;
  recallTime: number;
  rankTime: number;
  modelVersion: string;
  createdAt: string;
  completedAt: string;
}

export interface Conversation {
  conversationId: string;
  userId?: string;
  title: string;
  status?: string;
  resumeVersionId?: string | null;
  jobId?: string | null;
  messages?: Message[];
  createdAt: string;
  updatedAt: string;
  /** Prompt tokens from the most recent AI call (optional — absent on old conversations) */
  contextTokens?: number;
  /** Admin-configurable context window size */
  contextWindow?: number;
  /** Pre-computed usage ratio 0.0–1.0 */
  usageRatio?: number;
  /** Whether usage exceeds compact threshold */
  compactAdvised?: boolean;
  compactionRequestId?: string | null;
  aiReply?: AiReplyState;
}

export type AiReplyStatus = 'IDLE' | 'PENDING' | 'COMPLETED' | 'FAILED' | 'TIMED_OUT';

export interface AiReplyState {
  requestId: string | null;
  status: AiReplyStatus;
  errorCode?: string | null;
  startedAt?: string | null;
  completedAt?: string | null;
  userMessageSequence?: number | null;
  assistantMessageSequence?: number | null;
}

export interface Message {
  messageId: string;
  conversationId?: string;
  role: 'USER' | 'ASSISTANT';
  content: string;
  sequence?: number;
  fileUrl?: string | null;
  createdAt: string;
}

export interface TrackingEvent {
  eventId: string;
  trackingId: string;
  eventType: string;
  description: string;
  createdAt: string;
}

export interface Tracking {
  trackingId: string;
  userId: string;
  job: Job | null;
  companyName: string;
  jobTitle: string;
  status: 'PENDING' | 'APPLIED' | 'SCREENING' | 'INTERVIEWING' | 'OFFER' | 'ACCEPTED' | 'REJECTED' | 'WITHDRAWN';
  appliedAt: string;
  createdAt: string;
  updatedAt: string;
  notes: string | null;
  events: TrackingEvent[];
}

export interface CreateTrackingRequest {
  jobId?: string;
  companyName: string;
  jobTitle: string;
  status?: Tracking['status'];
  appliedAt?: string;
  notes?: string;
}

export interface UpdateTrackingRequest {
  companyName?: string;
  jobTitle?: string;
  status?: Tracking['status'];
  appliedAt?: string;
  notes?: string;
}

export interface TrackingStatsResponse {
  total: number;
  pending: number;
  applied: number;
  screening: number;
  interview: number;
  offer: number;
  rejected: number;
  withdrawn: number;
  successRate: number;
}

export interface CaptchaChallengeResponse {
  captchaId: string;
  targetX: number;
}

export interface CaptchaVerifyRequest {
  captchaId: string;
  offsetX: number;
}

export interface JobScoreRequest {
  resumeVersionId: string;
}

export interface JobScoreResponse {
  suitable: boolean;
  summary: string;
  finalScore: number;
  breakdown: {
    skillScore: number;
    experienceScore: number;
    overallScore: number;
  };
}

export interface JobScoreHistoryResponse {
  id: string;
  jobId: string;
  resumeVersionId: string;
  suitable: boolean;
  finalScore: number;
  skillScore: number;
  experienceScore: number;
  overallScore: number;
  summary: string;
  createdAt: string;
}

export interface UpdateJobRequest {
  title: string;
  company: string;
  salary: string;
  location: string;
  description: string;
  requirements: string[];
}


export type PurgeState = 'ACCEPTED' | 'CLEANING' | 'RETRY_WAIT' | 'NEEDS_VERIFICATION' | 'PURGED';

export interface PurgeProgress {
  state: PurgeState;
  requestedAt: string;
  completedAt: string | null;
}

export interface PurgeTask extends PurgeProgress {
  userId: string;
  origin: 'SELF' | 'ADMIN';
  pendingReason: string | null;
  openWork: number;
  unresolvedWork: number;
}
