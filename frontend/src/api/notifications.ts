import { api } from './http';

/** One notification (the bell, URS-SCH-006). */
export interface NotificationItem {
  id: string;
  kind: 'PULL_DUE' | 'PULL_OVERDUE' | 'TESTING_NOT_STARTED' | 'TESTING_NOT_COMPLETED' | string;
  title: string;
  detail: string;
  /** app path, e.g. /studies/{id} */
  link: string;
  createdAt: string;
  readAt: string | null;
}

export interface Inbox {
  unread: number;
  items: NotificationItem[];
}

export const notificationKeys = { inbox: ['notifications'] as const };

export const notificationsApi = {
  mine: () => api<Inbox>('GET', '/api/v1/notifications'),
  read: (id: string) => api<Inbox>('POST', `/api/v1/notifications/${id}/read`, {}),
  readAll: () => api<Inbox>('POST', '/api/v1/notifications/read-all', {}),
};
