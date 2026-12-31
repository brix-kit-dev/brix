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
 * @file Native Modal Component
 * @description Pure CSS modal/dialog component implementing ModalProps from UIAdapter contract.
 * @module @brix-sdk/infra-adapter-ui-native/components/NativeModal
 * @version 3.1.0
 */

import {
  useEffect,
  useCallback,
  useId,
  useRef,
  type FC,
  type CSSProperties,
} from 'react';
import { createPortal } from 'react-dom';
import type { ModalProps, ModalSize } from '@brix-sdk/runtime-sdk-api-web';
import { NativeIcon } from '../icons';
import { NativeButton } from './NativeButton';

// ============================================================================
// Style Constants
// ============================================================================

/**
 * Modal size widths
 */
const SIZE_WIDTHS: Record<ModalSize, string> = {
  small: '400px',
  medium: '600px',
  large: '900px',
  fullscreen: '100vw',
};

// ============================================================================
// One Dialog on Top of Another
// ============================================================================

/** The dialogs that are open, the one on top last: the keyboard belongs to that one alone. */
const openDialogs: HTMLElement[] = [];

function dialogOnTop(): HTMLElement | undefined {
  return openDialogs[openDialogs.length - 1];
}

// ============================================================================
// Component Implementation
// ============================================================================

/**
 * Native Modal Component
 *
 * <p>Pure CSS modal implementing ModalProps from UIAdapter contract.</p>
 */
export const NativeModal: FC<ModalProps> = ({
  open,
  title,
  size = 'medium',
  closeOnOverlayClick = true,
  closeOnEscape = true,
  showCloseButton = true,
  centered = true,
  width,
  footer,
  confirmText = 'OK',
  cancelText = 'Cancel',
  showCancel = true,
  confirmLoading = false,
  onClose,
  onConfirm,
  onCancel,
  afterOpen,
  afterClose,
  style,
  className,
  'data-testid': dataTestId,
  children,
}) => {
  const titleId = useId();
  const dialogRef = useRef<HTMLDivElement>(null);
  // Looked up while the dialog is rendered: its content may take the focus as soon as it is there.
  const focusedBefore = useRef<Element | null>(null);
  if (!open) {
    focusedBefore.current = null;
  } else if (!focusedBefore.current && typeof document !== 'undefined') {
    focusedBefore.current = document.activeElement;
  }

  // The dialog on top has the focus until it closes, and gives it back then
  useEffect(() => {
    const dialog = dialogRef.current;
    if (!open || !dialog) {
      return undefined;
    }
    const before = focusedBefore.current;
    const keepFocus = () => {
      if (dialogOnTop() === dialog && !dialog.contains(document.activeElement)) {
        dialog.focus();
      }
    };
    openDialogs.push(dialog);
    keepFocus();
    document.addEventListener('focusin', keepFocus);
    // Prevent body scroll when modal is open
    document.body.style.overflow = 'hidden';

    return () => {
      document.removeEventListener('focusin', keepFocus);
      openDialogs.splice(openDialogs.indexOf(dialog), 1);
      document.body.style.overflow = openDialogs.length > 0 ? 'hidden' : '';
      if (before instanceof HTMLElement) {
        before.focus();
      }
      if (document.activeElement === document.body) {
        // What had it is gone or disabled by now.
        dialogOnTop()?.focus();
      }
    };
  }, [open]);

  // Handle escape key press
  const handleKeyDown = useCallback((event: KeyboardEvent) => {
    if (closeOnEscape && event.key === 'Escape' && dialogOnTop() === dialogRef.current) {
      // The next dialog is on top as soon as this one has closed, and the key was not for that one.
      event.stopImmediatePropagation();
      onClose();
    }
  }, [closeOnEscape, onClose]);

  // Add/remove escape key listener
  useEffect(() => {
    if (open) {
      document.addEventListener('keydown', handleKeyDown);
      // Call afterOpen callback
      afterOpen?.();
    }

    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      if (!open) {
        afterClose?.();
      }
    };
  }, [open, handleKeyDown, afterOpen, afterClose]);

  // Handle overlay click
  const handleOverlayClick = () => {
    if (closeOnOverlayClick) {
      onClose();
    }
  };

  // Prevent click propagation from modal content
  const handleContentClick = (event: React.MouseEvent) => {
    event.stopPropagation();
  };

  // Handle cancel button
  const handleCancel = () => {
    onCancel?.();
    onClose();
  };

  // Don't render if not open
  if (!open) return null;

  // Overlay style
  const overlayStyle: CSSProperties = {
    position: 'fixed',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    backgroundColor: 'rgba(0, 0, 0, 0.5)',
    display: 'flex',
    alignItems: centered ? 'center' : 'flex-start',
    justifyContent: 'center',
    padding: centered ? '0' : '72px 16px 16px',
    zIndex: 1300,
    overflow: 'auto',
    outline: 'none',
  };

  // Modal content style
  const contentStyle: CSSProperties = {
    backgroundColor: '#ffffff',
    borderRadius: size === 'fullscreen' ? '0' : '8px',
    boxShadow: '0 11px 15px -7px rgba(0,0,0,0.2), 0 24px 38px 3px rgba(0,0,0,0.14), 0 9px 46px 8px rgba(0,0,0,0.12)',
    width: width ?? SIZE_WIDTHS[size],
    maxWidth: size === 'fullscreen' ? '100%' : 'calc(100vw - 32px)',
    maxHeight: size === 'fullscreen' ? '100vh' : 'calc(100vh - 96px)',
    display: 'flex',
    flexDirection: 'column',
    overflow: 'hidden',
    ...style,
  };

  // Header style
  const headerStyle: CSSProperties = {
    display: 'flex',
    alignItems: 'center',
    justifyContent: 'space-between',
    padding: '16px 24px',
    borderBottom: '1px solid rgba(0, 0, 0, 0.12)',
    flexShrink: 0,
  };

  // Title style
  const titleStyle: CSSProperties = {
    margin: 0,
    fontSize: '18px',
    fontWeight: 500,
    color: 'rgba(0, 0, 0, 0.87)',
  };

  // Close button style
  const closeButtonStyle: CSSProperties = {
    background: 'none',
    border: 'none',
    cursor: 'pointer',
    padding: '4px',
    display: 'flex',
    alignItems: 'center',
    justifyContent: 'center',
    color: 'rgba(0, 0, 0, 0.54)',
    borderRadius: '50%',
    transition: 'background-color 0.2s',
  };

  // Body style
  const bodyStyle: CSSProperties = {
    padding: '24px',
    overflow: 'auto',
    flex: 1,
  };

  // Footer style
  const footerStyle: CSSProperties = {
    display: 'flex',
    alignItems: 'center',
    justifyContent: 'flex-end',
    gap: '8px',
    padding: '16px 24px',
    borderTop: '1px solid rgba(0, 0, 0, 0.12)',
    flexShrink: 0,
  };

  // Render default footer if not provided and onConfirm exists
  const renderFooter = () => {
    // If footer is explicitly null, don't render
    if (footer === null) return null;

    // If custom footer provided, use it
    if (footer !== undefined) {
      return <div style={footerStyle}>{footer}</div>;
    }

    // Default footer with confirm/cancel buttons
    if (onConfirm || onCancel) {
      return (
        <div style={footerStyle}>
          {showCancel && (
            <NativeButton
              variant="text"
              onClick={handleCancel}
              data-testid={dataTestId ? `${dataTestId}-cancel` : undefined}
            >
              {cancelText}
            </NativeButton>
          )}
          {onConfirm && (
            <NativeButton
              variant="primary"
              onClick={onConfirm}
              loading={confirmLoading}
              data-testid={dataTestId ? `${dataTestId}-submit` : undefined}
            >
              {confirmText}
            </NativeButton>
          )}
        </div>
      );
    }

    return null;
  };

  // Create portal to render modal at document body
  const modalContent = (
    <div
      ref={dialogRef}
      tabIndex={-1}
      style={overlayStyle}
      onClick={handleOverlayClick}
      role="dialog"
      aria-modal="true"
      aria-labelledby={title ? titleId : undefined}
      data-testid={dataTestId}
    >
      <div style={contentStyle} className={className} onClick={handleContentClick}>
        {/* Header */}
        {(title || showCloseButton) && (
          <div style={headerStyle}>
            {title && (
              typeof title === 'string'
                ? <h2 id={titleId} style={titleStyle}>{title}</h2>
                : title
            )}
            {showCloseButton && (
              <button
                style={closeButtonStyle}
                onClick={onClose}
                aria-label="Close modal"
                data-testid={dataTestId ? `${dataTestId}-close` : undefined}
              >
                <NativeIcon name="close" size="small" />
              </button>
            )}
          </div>
        )}

        {/* Body */}
        <div style={bodyStyle}>{children}</div>

        {/* Footer */}
        {renderFooter()}
      </div>
    </div>
  );

  // Use portal if document.body exists (SSR safety)
  if (typeof document !== 'undefined') {
    return createPortal(modalContent, document.body);
  }

  return modalContent;
};

NativeModal.displayName = 'NativeModal';

export default NativeModal;
