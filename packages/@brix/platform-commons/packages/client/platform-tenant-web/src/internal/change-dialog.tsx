/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file The dialog in which the staff changes something: what happens, what has to be filled in, why it has not been
 * done, and what has been done when it has.
 */

import { useEffect, useRef, type ReactNode } from 'react';
import { useUI } from '@brix-sdk/runtime-sdk-react';

export interface ChangeDialogProps {
  readonly title: string;
  /** What happens as soon as somebody goes on. */
  readonly effect: string;
  readonly confirm: string;
  readonly danger?: boolean;
  /** While the server has not answered, the dialog stays. Its fields have to be closed then, too. */
  readonly sending: boolean;
  /** Why it has not been done. */
  readonly refusal: string | null;
  /** What has been done, and what somebody can do next; there is nothing to fill in any more then. */
  readonly done: { readonly title: string; readonly said: string; readonly next?: string } | null;
  readonly onConfirm: () => void;
  readonly onClose: () => void;
  /** The fields. */
  readonly children?: ReactNode;
}

export function ChangeDialog(props: ChangeDialogProps) {
  const { Alert, Button, Modal, Stack, Typography } = useUI();
  const { done, refusal, sending, onClose } = props;
  const outcome = useRef<HTMLDivElement>(null);
  const isDone = done !== null;

  // The button that had the focus is closed or gone by now, and a small window may not show what is below the fields.
  useEffect(() => {
    if (refusal || isDone) outcome.current?.focus();
  }, [refusal, isDone]);

  return (
    <Modal
      open
      title={done?.title ?? props.title}
      onClose={onClose}
      closeOnEscape={!sending}
      closeOnOverlayClick={false}
      showCloseButton={!sending}
      footer={done ? (
        <Button onClick={onClose}>关闭</Button>
      ) : (
        <>
          <Button variant="text" onClick={onClose} disabled={sending}>取消</Button>
          <Button variant={props.danger ? 'danger' : 'primary'} onClick={props.onConfirm} loading={sending}>
            {props.confirm}
          </Button>
        </>
      )}
    >
      {done ? (
        <div ref={outcome} tabIndex={-1} style={{ overflowWrap: 'anywhere' }}>
          <Stack spacing={16}>
            <Alert severity="success">{done.said}</Alert>
            {done.next ? <Typography variant="body2">{done.next}</Typography> : null}
          </Stack>
        </div>
      ) : (
        <div style={{ overflowWrap: 'anywhere' }}>
          <Stack spacing={16}>
            <Typography variant="body2">{props.effect}</Typography>
            {props.children}
            {refusal ? <div ref={outcome} tabIndex={-1}><Alert severity="error">{refusal}</Alert></div> : null}
          </Stack>
        </div>
      )}
    </Modal>
  );
}
