/**
 * Copyright 2026 Brix Platform Authors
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
/**
 * @file Event-Related Type Definitions
 * @description The event bus inside one page: its contract, its handlers and how a subscription ends
 * @module @brix-sdk/runtime-sdk-api-web/types/event
 * @version 3.3.0
 */

// =========================================
// Event Handler
// =========================================

/**
 * Event Handler
 *
 * @typeParam T - Event payload type
 */
export type EventHandler<T = unknown> = (payload: T) => void;

/**
 * Unsubscribe Function
 */
export type Unsubscribe = () => void;

// =========================================
// Event Bus Capability
// =========================================

/**
 * Event Bus Capability Type Identifier
 */
export const EventBusCapabilityType = Symbol.for('EventBusCapability');

/**
 * Event Bus Capability Contract
 *
 * <p>Provides cross-plugin communication capability for plugins.</p>
 *
 * <h3>Usage Example</h3>
 * ```typescript
 * const eventBus = context.getCapability<EventBusCapability>(EventBusCapabilityType);
 *
 * // Emit event
 * eventBus.emit('booking:selected', { bookingId: '123' });
 *
 * // Subscribe to event
 * const unsubscribe = eventBus.on('booking:selected', (payload) => {
 *   console.log('Booking selected:', payload);
 * });
 * ```
 */
export interface EventBusCapability {
  /**
   * Emit event
   *
   * @param eventType Event type
   * @param payload Event payload
   */
  emit(eventType: string, payload: unknown): void;

  /**
   * Subscribe to event
   *
   * @param eventType Event type
   * @param handler Event handler
   * @returns Unsubscribe function
   */
  on(eventType: string, handler: EventHandler): () => void;

  /**
   * Unsubscribe from event
   *
   * @param eventType Event type
   * @param handler Event handler
   */
  off(eventType: string, handler: EventHandler): void;
}
