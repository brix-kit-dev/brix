/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file CreateSuperAdminDialog — adds a platform administrator. A mail brings them the link to their setup; nobody sees
 * it here.
 */

import { useState } from 'react';
import { useI18n } from '@brix-sdk/runtime-sdk-react';
import { useCreateSuperAdmin } from '../hooks/useCreateSuperAdmin';
import { I18N_KEYS, I18N_NAMESPACE, makeT } from '../i18n';
import { AdminDialog } from '../internal/admin-dialog';
import { useUIStrict } from '../internal/ui-kit';

const TEXTS = I18N_KEYS.admins;

/** The plain address, as the server takes it and a browser's own e-mail field, in a domain with a dot. */
const ADDRESS = new RegExp(
  "^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
  + '@[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$');

export interface CreateSuperAdminDialogProps {
  onClose: () => void;
}

export function CreateSuperAdminDialog(props: CreateSuperAdminDialogProps): JSX.Element {
  const { Input } = useUIStrict();
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const { create, loading, error } = useCreateSuperAdmin();
  const [username, setUsername] = useState('');
  const [email, setEmail] = useState('');
  const [notes, setNotes] = useState('');
  const [tried, setTried] = useState(false);
  /** Who has been added, as they were sent. */
  const [added, setAdded] = useState<{ name: string; email: string } | null>(null);
  const person = { name: username.trim(), email: email.trim() };
  const nameMissing = person.name === '';
  const emailInvalid = !ADDRESS.test(person.email);

  async function add(): Promise<void> {
    setTried(true);
    if (nameMissing || emailInvalid) return;
    try {
      await create({
        username: person.name, email: person.email, ...(notes.trim() ? { notes: notes.trim() } : {}),
      });
    } catch {
      return; // The dialog says why.
    }
    setAdded(person);
  }

  return (
    <AdminDialog
      title={tt(TEXTS.addTitle)}
      effect={tt(TEXTS.addEffect)}
      confirm={tt(TEXTS.addConfirm)}
      sending={loading}
      failure={error}
      done={added ? { said: tt(TEXTS.added, added), next: tt(TEXTS.addedNext) } : undefined}
      tt={tt}
      onConfirm={() => void add()}
      onClose={props.onClose}
      data-testid="super-admin-create"
    >
      <Input
        label={tt(TEXTS.name)}
        value={username}
        onChange={(event) => setUsername(event.target.value)}
        error={tried && nameMissing}
        helperText={tried && nameMissing ? tt(TEXTS.nameMissing) : undefined}
        maxLength={128}
        disabled={loading}
        autoComplete="off"
        required
        fullWidth
        data-testid="super-admin-create-name"
      />
      <Input
        type="email"
        label={tt(TEXTS.email)}
        value={email}
        onChange={(event) => setEmail(event.target.value)}
        error={tried && emailInvalid}
        helperText={tt(tried && emailInvalid ? TEXTS.emailInvalid : TEXTS.emailHint)}
        maxLength={254}
        disabled={loading}
        autoComplete="off"
        required
        fullWidth
        data-testid="super-admin-create-email"
      />
      <Input
        label={tt(TEXTS.notes)}
        value={notes}
        onChange={(event) => setNotes(event.target.value)}
        helperText={tt(TEXTS.notesHint)}
        maxLength={1000}
        disabled={loading}
        autoComplete="off"
        fullWidth
        data-testid="super-admin-create-notes"
      />
    </AdminDialog>
  );
}
