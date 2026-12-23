/** API response shapes mirrored from the Spring Boot view records. */

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  userId: string;
  role: 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN';
  displayName: string;
}

export interface OrderItem {
  name: string;
  unitPrice: number;
  quantity: number;
  lineTotal: number;
}

export interface OrderEvent {
  type: string;
  fromStatus: string | null;
  toStatus: string | null;
  actorRole: string;
  message: string;
  occurredAt: string;
}

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED';

export interface Order {
  id: string;
  status: OrderStatus;
  total: number;
  currency: string;
  subtotal: number;
  deliveryFee: number;
  paymentStatus: string;
  restaurantId: string;
  restaurantName: string;
  destinationAddress: string;
  destinationLat: number;
  destinationLng: number;
  items: OrderItem[];
  etaSeconds: number | null;
  etaDistanceMeters: number | null;
  assignedRiderId: string | null;
  cancelReason: string | null;
  placedAt: string | null;
  acceptedAt: string | null;
  readyAt: string | null;
  pickedUpAt: string | null;
  deliveredAt: string | null;
  cancelledAt: string | null;
  events: OrderEvent[];
}

export interface Rider {
  id: string;
  name: string;
  capacity: number;
  activeLoad: number;
  status: 'ONLINE' | 'OFFLINE';
  lastLat: number | null;
  lastLng: number | null;
}

export interface AdminStats {
  ordersByStatus: Record<string, number>;
  pendingOffers: number;
  unpublishedOutbox: number;
  deadLetters: number;
  onlineRiders: number;
  totalRiders: number;
}

/** Payload of a `rider` frame on the tracking stream. */
export interface RiderPositionEvent {
  orderId: string;
  riderId: string;
  lat: number;
  lng: number;
  etaSeconds: number | null;
  etaDistanceMeters: number | null;
  phase: string;
  at: string;
}

/** Payload of a `status` frame on the tracking stream. */
export interface StatusEvent {
  orderId: string;
  status: OrderStatus;
  assignedRiderId: string | null;
  etaSeconds: number | null;
  etaDistanceMeters: number | null;
  at: string;
}

/** Payload of an `assigned` frame on the tracking stream. */
export interface AssignedEvent {
  orderId: string;
  riderId: string;
  etaSeconds: number | null;
  etaDistanceMeters: number | null;
  at: string;
}
