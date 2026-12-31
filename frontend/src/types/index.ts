/** Shapes of the REST API. */
export type Permission = 'NONE' | 'VIEWER' | 'COMMENTER' | 'EDITOR' | 'OWNER';
export type Role = 'OWNER' | 'ADMIN' | 'EDITOR' | 'COMMENTER' | 'VIEWER';

export interface Me { id: string; email: string; username: string; displayName: string; emailNotifications: boolean; avatar: string | null }
export interface PublicUser { id: string; username: string; displayName: string; avatar: string | null }

export interface Workspace {
  id: string; name: string; type: 'PERSONAL' | 'TEAM'; role: Role; rootFolderId: string;
  limitBytes: number; usedBytes: number; reservedBytes: number; memberCount: number;
}
export interface Member { userId: string; username: string; displayName: string; avatar: string | null; role: Role; joinedAt: string }
export interface Invitation {
  id: string; workspaceId: string; workspaceName: string; invitedEmail: string; role: Role; invitedBy: string; expiresAt: string;
}

export interface Item {
  id: string; workspaceId: string; parentId: string | null; name: string; type: 'FILE' | 'FOLDER'; contentType: string | null; sizeBytes: number;
  ownerId: string; ownerName: string; ownerAvatar: string | null; createdAt: string; modifiedAt: string; deletedAt: string | null; rowVersion: number;
  state: 'READY' | 'PROCESSING' | 'BLOCKED'; favourite: boolean; hasThumbnail: boolean;
}
export interface ItemDetails { item: Item; permission: Permission; path: { id: string; name: string }[] }
export interface Page<T> { items: T[]; nextCursor: string | null }

export interface UploadSession {
  id: string; status: 'INITIATED' | 'UPLOADING' | 'FINALIZING' | 'COMPLETED' | 'CANCELLED' | 'EXPIRED' | 'FAILED';
  fileName: string; sizeBytes: number; partSize: number; partCount: number;
  receivedParts: { number: number; sizeBytes: number; checksum: string }[]; expiresAt: string; fileId: string | null; failureCode: string | null;
}

export interface Version {
  id: string; versionNumber: number; sizeBytes: number; status: 'QUARANTINED' | 'AVAILABLE' | 'REJECTED' | 'DELETING';
  checksum: string | null; restoredFrom: number | null; createdByName: string; createdAt: string; current: boolean;
}
export interface Preview { status: 'PENDING' | 'READY' | 'UNSUPPORTED' | 'FAILED'; contentType: string | null; errorCode: string | null; errorMessage: string | null }
export interface Comment {
  id: string; parentCommentId: string | null; authorId: string; authorName: string; content: string; createdAt: string; editedAt: string | null; deletedAt: string | null;
}
export interface Activity { id: number; fileId: string; fileName: string; actorName: string | null; action: string; createdAt: string }
export interface Grant { id: string; userId: string; username: string; displayName: string; level: Permission }
export interface ShareLink { id: string; createdAt: string; expiresAt: string; passwordProtected: boolean }
export interface Notification { id: string; type: string; payload: Record<string, string>; createdAt: string; readAt: string | null }
export interface Session { id: string; userAgent: string | null; createdAt: string; lastUsedAt: string; current: boolean }

export type CallStatus = 'INITIATED' | 'RINGING' | 'CONNECTING' | 'CONNECTED' | 'RECONNECTING' | 'REJECTED' | 'MISSED' | 'CANCELLED' | 'ENDED' | 'FAILED';
export interface Call {
  id: string; status: CallStatus; caller: PublicUser; receiver: PublicUser; startedAt: string; connectedAt: string | null; endedAt: string | null;
  endReason: string | null; durationSeconds: number | null;
}

export interface Job {
  id: string; jobType: string; resourceName: string | null; status: string; attempt: number; maxAttempts: number; nextRetryAt: string | null;
  errorCode: string | null; errorMessage: string | null; createdAt: string; completedAt: string | null;
}
export interface StorageStats {
  workspaces: { workspaceId: string; name: string; type: string; usedBytes: number; reservedBytes: number; limitBytes: number; files: number; retainedVersionBytes: number }[];
  types: { category: string; files: number; bytes: number }[]; sharedFiles: number;
}
export interface ActivityDay { day: string; uploads: number; downloads: number }
