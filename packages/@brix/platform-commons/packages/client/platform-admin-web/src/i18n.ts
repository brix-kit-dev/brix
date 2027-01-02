/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file i18n keys for `@brix-sdk/platform-admin-web`.
 *
 * All page strings are looked up via `useI18n('platform-admin').t(key, fallback)`.
 * Hosts that wish to localise this SDK must register a translation bundle
 * for the `platform-admin` namespace using `useI18n.addResourceBundle()`.
 *
 * The English fallbacks below double as the "source of truth" for translators.
 */

export const I18N_NAMESPACE = 'platform-admin';

export const I18N_KEYS = Object.freeze({
  // Common
  common: {
    loading: ['common.loading', 'Loading…'],
    empty: ['common.empty', 'No data'],
    error: ['common.error', 'Something went wrong'],
    retry: ['common.retry', 'Retry'],
    confirm: ['common.confirm', 'Confirm'],
    cancel: ['common.cancel', 'Cancel'],
    save: ['common.save', 'Save'],
    close: ['common.close', 'Close'],
    refresh: ['common.refresh', 'Refresh'],
    actions: ['common.actions', 'Actions'],
    copy: ['common.copy', 'Copy'],
    apply: ['common.apply', 'Apply'],
    total: ['common.total', 'Total'],
    currentPage: ['common.currentPage', 'Current page'],
  },
  // A request that failed
  failure: {
    signedOut: ['failure.signedOut', 'Your session has ended. Reload the page to sign in again.'],
    notAllowed: ['failure.notAllowed', 'You are not allowed to do this.'],
    notConfirmed: [
      'failure.notConfirmed',
      'This has not been done, because nobody has confirmed that it is you. Try again, and confirm with your passkey.'
        + ' If you have just done that, tell your operators.',
    ],
    notThere: ['failure.notThere', 'This is not there, or not any more. Refresh the page.'],
    changed: ['failure.changed', 'This is not possible as things are now. Refresh the page and look again.'],
    tooMany: ['failure.tooMany', 'Too many requests. Wait a minute and try again.'],
    refused: ['failure.refused', 'The server did not accept this.'],
    serverFailed: ['failure.serverFailed', 'The server could not do this. Try again in a moment.'],
    noAnswer: ['failure.noAnswer', 'The server did not answer. Refresh the page before you try again.'],
  },
  bootstrap: {
    title: ['bootstrap.title', 'Platform Bootstrap'],
    subtitle: ['bootstrap.subtitle', 'Create the first platform super administrator and send the setup link by email.'],
    closed: ['bootstrap.closed', 'Bootstrap mode is closed.'],
    setupCode: ['bootstrap.setupCode', 'Bootstrap setup code'],
    username: ['bootstrap.username', 'Username'],
    email: ['bootstrap.email', 'Email'],
    displayName: ['bootstrap.displayName', 'Display name'],
    submit: ['bootstrap.submit', 'Create first admin'],
    refusedCode: [
      'bootstrap.refusedCode',
      'This is not the setup code of this installation. Ask whoever runs the server for it.',
    ],
    refusedLate: [
      'bootstrap.refusedLate',
      'The setup code works only for a short time after the server has started. Ask whoever runs the server to start the server again, then submit this form at once.',
    ],
    refusedAddress: [
      'bootstrap.refusedAddress',
      'This page works only at the address that the server is configured with. Ask whoever runs the server, and open it there.',
    ],
    refusedSession: [
      'bootstrap.refusedSession',
      'The time for this form is over, or somebody else has entered the setup code. Submit it again.',
    ],
    refusedNoSession: [
      'bootstrap.refusedNoSession',
      'The browser did not send what the form needs. Submit it again. If that does not help, open this page with an https address.',
    ],
    refusedTooMany: [
      'bootstrap.refusedTooMany',
      'Too many attempts came from your network. Wait before you submit the form again: after wrong setup codes, 15 minutes.',
    ],
    refusedEmail: [
      'bootstrap.refusedEmail',
      'There is an account with this email address already. If you have just created it, look for the mail. If not, use another address.',
    ],
    refusedOver: [
      'bootstrap.refusedOver',
      'This installation has its administrator already, or its first setup is switched off. Open /platform to sign in.',
    ],
    refusedNotThere: [
      'bootstrap.refusedNotThere',
      'The server does not offer this. If it has just started, submit the form again in a minute. If not, whoever runs it has to set brix.identity-provider.enabled to true.',
    ],
    refusedUnclear: [
      'bootstrap.refusedUnclear',
      "There is no clear answer from the server. Submit the form again in a minute: nobody is created twice. If that does not help, the reason is in the server's log.",
    ],
    refusedOutage: [
      'bootstrap.refusedOutage',
      "The server cannot do this for now, and nobody was created. Submit the form again in a minute. If that does not help, the reason is in the server's log.",
    ],
    sentTitle: ['bootstrap.sentTitle', 'Setup Link Sent'],
    sentSubtitle: ['bootstrap.sentSubtitle', 'The first platform administrator can now set up their sign-in.'],
    sentBadge: ['bootstrap.sentBadge', 'Setup link sent'],
    sentBody: ['bootstrap.sentBody', 'The first platform administrator was created and the setup link was sent by email.'],
    sentNextTitle: ['bootstrap.sentNextTitle', 'Next steps'],
    sentNextMail: ['bootstrap.sentNextMail', "Open the email in the new administrator's mailbox."],
    sentNextPasskey: ['bootstrap.sentNextPasskey', 'Follow its link and register a passkey.'],
    sentNextCodes: ['bootstrap.sentNextCodes', 'Store the recovery codes, then sign in.'],
    sentSignIn: ['bootstrap.sentSignIn', 'Sign in'],
  },
  // Dashboard
  dashboard: {
    title: ['dashboard.title', 'Platform Dashboard'],
    welcome: ['dashboard.welcome', 'Welcome, {{name}}'],
    roleFallback: ['dashboard.roleFallback', 'Platform Admin'],
    workspaceCount: ['dashboard.workspaceCount', '{{count}} workspaces'],
    sectionTitle: ['dashboard.sectionTitle', 'Operations'],
    openWorkspace: ['dashboard.openWorkspace', 'Open'],
    cardAdmins: ['dashboard.cardAdmins', 'Manage Super Admins'],
    cardAdminsArea: ['dashboard.cardAdminsArea', 'Access'],
    cardAdminsDescription: [
      'dashboard.cardAdminsDescription',
      'Operator accounts, platform roles and privileged access.',
    ],
    cardTenants: ['dashboard.cardTenants', 'Manage Tenants'],
    cardTenantsArea: ['dashboard.cardTenantsArea', 'Tenants'],
    cardTenantsDescription: [
      'dashboard.cardTenantsDescription',
      'Tenant lifecycle, status control and commercial readiness.',
    ],
    cardAudit: ['dashboard.cardAudit', 'Audit Log'],
    cardAuditArea: ['dashboard.cardAuditArea', 'Audit'],
    cardAuditDescription: [
      'dashboard.cardAuditDescription',
      'Security-sensitive actions and platform operation history.',
    ],
    cardMessages: ['dashboard.cardMessages', 'Messages'],
    cardMessagesArea: ['dashboard.cardMessagesArea', 'Operation'],
    cardMessagesDescription: [
      'dashboard.cardMessagesDescription',
      'What the modules send each other: how far it has come, and what has stopped.',
    ],
    cardLicense: ['dashboard.cardLicense', 'License / Quota'],
    cardLicenseArea: ['dashboard.cardLicenseArea', 'Delivery'],
    cardLicenseDescription: [
      'dashboard.cardLicenseDescription',
      'Installation tenant quota, license state and tenant admission readiness.',
    ],
    cardAccountSecurity: ['dashboard.cardAccountSecurity', 'Account Security'],
    cardAccountSecurityArea: ['dashboard.cardAccountSecurityArea', 'Account'],
    cardAccountSecurityDescription: [
      'dashboard.cardAccountSecurityDescription',
      'Your own passkeys and recovery codes.',
    ],
  },
  // Admin list
  admin: {
    setupLinkPending: [
      'admin.setupLinkPending',
      'Setup link delivery was not accepted. No credentials were returned.',
    ],
    requiredField: ['admin.requiredField', 'This field is required'],
    invalidEmail: ['admin.invalidEmail', 'Invalid email format'],
    invalidUsername: [
      'admin.invalidUsername',
      'Username must be 3–64 chars: letters, digits, _ . -',
    ],
  },
  // The administrators, and what one of them does to another.
  admins: {
    title: ['admins.title', 'Platform administrators'],
    subtitle: [
      'admins.subtitle',
      'Who administers the whole platform. Have two of them at least: when one cannot sign in, the other one helps.',
    ],
    refresh: ['admins.refresh', 'Refresh'],
    loading: ['admins.loading', 'Loading…'],
    none: ['admins.none', 'There is nobody here.'],
    shownOf: ['admins.shownOf', '{{shown}} of {{all}} are shown, the present administrators first.'],
    onlyOne: [
      'admins.onlyOne',
      'Only one administrator can sign in now. If that one loses their passkeys and recovery codes, nobody but an operator can help. Have a second one: add somebody, or remind whoever has been added to finish their setup.',
    ],
    colName: ['admins.colName', 'Name'],
    colState: ['admins.colState', 'State'],
    colLastLogin: ['admins.colLastLogin', 'Last login'],
    colAdded: ['admins.colAdded', 'Added'],
    colActions: ['admins.colActions', 'Actions'],
    own: ['admins.own', '{{name}} (you)'],
    never: ['admins.never', 'Never'],
    stateReady: ['admins.stateReady', 'Active'],
    stateSetup: ['admins.stateSetup', 'Setup not finished'],
    stateClosed: ['admins.stateClosed', 'Account closed'],
    stateRevoked: ['admins.stateRevoked', 'Revoked'],

    cancel: ['admins.cancel', 'Cancel'],
    close: ['admins.close', 'Close'],
    sent: ['admins.sent', 'The link has been sent'],
    textInvalid: [
      'admins.textInvalid',
      'Enter one line of at most 200 characters, without @, :// and hidden characters.',
    ],
    emailRegistered: [
      'admins.emailRegistered',
      'This address has an account here already; that of an employee of a tenant counts, too. If you have just added them, close this form and look at the list. If not, take another address.',
    ],
    cannotSend: ['admins.cannotSend', 'This host cannot send mail yet, so nothing has been done. Tell your operators.'],
    notSent: [
      'admins.notSent',
      'The mail server has not taken the mail, so nothing has changed. If one arrives all the same, its link does not work. Try again in a moment; if that does not help, tell your operators.',
    ],
    unrecorded: [
      'admins.unrecorded',
      'They may have been added, but the audit log does not have it. Change nothing, and press the button again: nobody is added twice, and no second mail goes out.',
    ],
    unclear: [
      'admins.unclear',
      'Nobody knows yet whether this has been done. Keep this form open and what is in it as it is, and press the button again in a moment: nothing is done twice. If that does not help, tell your operators.',
    ],

    add: ['admins.add', 'Add administrator'],
    addTitle: ['admins.addTitle', 'Add a platform administrator'],
    addEffect: [
      'admins.addEffect',
      'A mail brings them a link, which works for 24 hours, once. Whoever opens it first becomes an administrator of the whole platform, so check the address letter by letter.',
    ],
    name: ['admins.name', 'Name'],
    nameMissing: ['admins.nameMissing', 'Enter a name.'],
    email: ['admins.email', 'Mail address'],
    emailHint: ['admins.emailHint', 'One that has no account here yet, not even as an employee of a tenant.'],
    emailInvalid: ['admins.emailInvalid', 'Enter one mail address, such as name@example.com.'],
    notes: ['admins.notes', 'Note (optional)'],
    notesHint: ['admins.notesHint', 'This page shows it: the department, for example, or a ticket number.'],
    addConfirm: ['admins.addConfirm', 'Add, and send the link'],
    added: ['admins.added', '{{name}} has been added, and the link is on its way to {{email}}.'],
    addedNext: [
      'admins.addedNext',
      'Until they have registered a passkey, the list says "Setup not finished". If no mail arrives, or the link has expired, reset them: that sends another one. If the address was wrong, revoke them at once.',
    ],

    reset: ['admins.reset', 'Reset'],
    resetTitle: ['admins.resetTitle', 'Reset {{name}}'],
    resetEffect: [
      'admins.resetEffect',
      'This works at once: their passkeys, recovery codes and earlier links are void, and they are signed out of the platform console. A mail to {{email}} brings them a link, which works for 12 hours, to register a passkey again.',
    ],
    resetReason: ['admins.resetReason', 'Why they are reset'],
    resetReasonHint: [
      'admins.resetReasonHint',
      'The audit log keeps it for good. For example: lost the phone, ticket 4711. No names, telephone numbers, mail addresses or links.',
    ],
    confirmation: ['admins.confirmation', 'How you have made sure of the person'],
    confirmationHint: [
      'admins.confirmationHint',
      'Do not rely on a mail: somebody else may read that mailbox. Meet them, or call a number that you already had. The audit log keeps this, too.',
    ],
    resetConfirm: ['admins.resetConfirm', 'Reset, and send the link'],
    resetDone: ['admins.resetDone', '{{name}} has been reset, and the new link is on its way to {{email}}.'],
    resetNext: [
      'admins.resetNext',
      'Until they have registered a passkey, the list says "Setup not finished". If no mail arrives, or the link has expired, reset them once more.',
    ],

    revoke: ['admins.revoke', 'Revoke'],
    revokeTitle: ['admins.revokeTitle', 'Revoke {{name}}'],
    revokeEffect: [
      'admins.revokeEffect',
      'This works at once: they are no platform administrator any more, they are signed out of the platform console, and a link that they have not used is void. A mail tells them. Only your operators can undo it.',
    ],
    revokeReason: ['admins.revokeReason', 'Why they are revoked'],
    revokeReasonHint: [
      'admins.revokeReasonHint',
      'The audit log keeps it for good. For example: has left the company, ticket 4711. No names, telephone numbers, mail addresses or links.',
    ],
    revoked: ['admins.revoked', '{{name}} is no platform administrator any more.'],
  },
  audit: {
    title: ['audit.title', 'Platform Audit Log'],
    subtitle: [
      'audit.subtitle',
      'Review security-sensitive platform actions with actor, target, tenant and result context.',
    ],
    // Identity facts reach the log through the platform audit owner's inbox (P4 design §8).
    freshness: [
      'audit.freshness',
      'New records can take a few seconds to appear; refresh to see them.',
    ],
    summaryTotal: ['audit.summaryTotal', 'Total events'],
    summarySuccess: ['audit.summarySuccess', 'Success on page'],
    summaryFailure: ['audit.summaryFailure', 'Failures on page'],
    summaryFiltered: ['audit.summaryFiltered', 'Filtered view'],
    colTime: ['audit.colTime', 'Time'],
    colActor: ['audit.colActor', 'Actor'],
    colAction: ['audit.colAction', 'Action'],
    colTarget: ['audit.colTarget', 'Target'],
    colTenant: ['audit.colTenant', 'Tenant'],
    manyTenants: ['audit.manyTenants', '{{first}} and {{n}} more'],
    colResult: ['audit.colResult', 'Result'],
    colReason: ['audit.colReason', 'Reason'],
    colIp: ['audit.colIp', 'IP'],
    filterAction: ['audit.filterAction', 'Filter by action'],
    filterResult: ['audit.filterResult', 'Filter by result'],
    resultSuccess: ['audit.resultSuccess', 'SUCCESS'],
    resultFailure: ['audit.resultFailure', 'FAILURE'],
  },
  // Messages between modules
  messages: {
    title: ['messages.title', 'Messages'],
    subtitle: [
      'messages.subtitle',
      'How far the messages between modules have come. Nothing can be changed here, and each look is recorded in the audit log.',
    ],
    refresh: ['messages.refresh', 'Refresh'],
    loading: ['messages.loading', 'Loading…'],
    seconds: ['messages.seconds', '{{n}} s'],
    minutes: ['messages.minutes', '{{n}} min'],
    hours: ['messages.hours', '{{n}} h'],
    days: ['messages.days', '{{n}} d'],
    // The numbers
    waiting: ['messages.waiting', 'Waiting to be sent'],
    waitingHint: ['messages.waitingHint', 'Not at Kafka yet'],
    waitingOldest: ['messages.waitingOldest', 'Not at Kafka yet; the oldest has waited {{time}}'],
    unfinished: ['messages.unfinished', 'Not finished yet'],
    unfinishedHint: ['messages.unfinishedHint', 'At Kafka; their modules are not done with them'],
    atMost: ['messages.atMost', 'at most {{n}}'],
    unsent: ['messages.unsent', 'Could not be sent'],
    unhandled: ['messages.unhandled', 'Could not be handled'],
    stoppedHint: ['messages.stoppedHint', 'Stopped; wait for an operator'],
    notKnown: ['messages.notKnown', 'Not readable now'],
    unread: [
      'messages.unread',
      'The messages of these modules cannot be read now: {{modules}}. This page shows only what the others have.',
    ],
    // What each module takes
    subscriptions: ['messages.subscriptions', 'What each module takes'],
    colTaker: ['messages.colTaker', 'Module'],
    colTakes: ['messages.colTakes', 'Takes'],
    noSubscriptions: ['messages.noSubscriptions', 'No module of this host takes messages.'],
    // What has stopped
    stopped: ['messages.stopped', 'Stopped messages'],
    colPlace: ['messages.colPlace', 'Where it stopped'],
    colReason: ['messages.colReason', 'Reason'],
    colAttempts: ['messages.colAttempts', 'Tries'],
    colSince: ['messages.colSince', 'Stopped at'],
    placeOutbox: ['messages.placeOutbox', '{{module}} could not send it'],
    placeSubscription: ['messages.placeSubscription', '{{module}} could not handle it'],
    unreadable: ['messages.unreadable', 'A record that is no message'],
    stoppedHelp: [
      'messages.stoppedHelp',
      'The logs say what exactly went wrong; look there for the trace ID of the message. Messages are sent again or discarded with the operator endpoints on the server, not here.',
    ],
    // The latest messages
    latest: ['messages.latest', 'Latest messages'],
    colTime: ['messages.colTime', 'Written at'],
    colType: ['messages.colType', 'Type'],
    colPublisher: ['messages.colPublisher', 'Sent by'],
    colTenant: ['messages.colTenant', 'Tenant'],
    colStatus: ['messages.colStatus', 'Status'],
    colId: ['messages.colId', 'ID'],
    platform: ['messages.platform', 'Platform'],
    command: ['messages.command', 'Command'],
    statusWaiting: ['messages.statusWaiting', 'Waiting to be sent'],
    statusSent: ['messages.statusSent', 'Sent'],
    statusParked: ['messages.statusParked', 'Could not be sent'],
    statusDiscarded: ['messages.statusDiscarded', 'Discarded'],
    any: ['messages.any', 'Any'],
    before: ['messages.before', 'Before'],
    beforeHint: ['messages.beforeHint', 'Such as 2026-12-30 19:26'],
    find: ['messages.find', 'Find'],
    latestAgain: ['messages.latestAgain', 'Back to the latest'],
    older: ['messages.older', 'Older messages'],
    none: ['messages.none', 'There are no messages.'],
    noneFound: ['messages.noneFound', 'No message is like that.'],
    noneRead: ['messages.noneRead', 'The modules that can be read have none.'],
    notShown: [
      'messages.notShown',
      'Not shown: messages whose loss does not matter (declared BEST_EFFORT), and those sent more than 14 days ago.',
    ],
    // One message
    close: ['messages.close', 'Close'],
    stepWritten: ['messages.stepWritten', 'Written to the outbox'],
    writtenBy: ['messages.writtenBy', '{{time}}, by {{module}}'],
    stepKafka: ['messages.stepKafka', 'Sent to Kafka'],
    notSentYet: ['messages.notSentYet', 'Waiting to be sent'],
    notSentYetAgain: ['messages.notSentYetAgain', 'Waiting to be sent: an operator has sent it again'],
    notSentYetAfter: ['messages.notSentYetAfter', 'Waiting to be sent; tried {{n}} times, the last time {{reason}}'],
    notSent: ['messages.notSent', '{{time}}: could not be sent ({{reason}}), tried {{n}} times; waits for an operator'],
    given: ['messages.given', '{{time}}: discarded by an operator'],
    stepHandled: ['messages.stepHandled', '{{module}} handles it'],
    handledRecorded: ['messages.handledRecorded', '{{time}}: has a record of it'],
    handledSucceeded: ['messages.handledSucceeded', '{{time}}: carried out'],
    handledDuplicate: ['messages.handledDuplicate', '{{time}}: asked for before; not carried out a second time'],
    handledConflict: ['messages.handledConflict', '{{time}}: conflicts with an earlier request ({{reason}})'],
    handledRejected: ['messages.handledRejected', '{{time}}: refused ({{reason}})'],
    handledDiscarded: ['messages.handledDiscarded', '{{time}}: discarded'],
    handledParked: [
      'messages.handledParked',
      '{{time}}: could not handle it ({{reason}}), tried {{n}} times; waits for an operator',
    ],
    handledNone: ['messages.handledNone', 'No record of it yet'],
    handledUnknown: ['messages.handledUnknown', 'Not readable now'],
    noTaker: ['messages.noTaker', 'No module of this host takes it.'],
    reasonHandlerFailed: ['messages.reasonHandlerFailed', 'the handler failed, {{code}}'],
    reasonNone: ['messages.reasonNone', 'no reason given'],
    trace: ['messages.trace', 'Trace ID'],
    traceHint: ['messages.traceHint', 'The logs name the same thing by it.'],
    // What it says
    content: ['messages.content', 'What it says'],
    showContent: ['messages.showContent', 'Show what it says'],
    contentHint: [
      'messages.contentHint',
      'The audit log first records who looked at which message; then it is shown. Personal, health and secret values are left out, whoever asks.',
    ],
    masked: ['messages.masked', 'left out: {{what}}'],
    maskedPersonal: ['messages.maskedPersonal', 'personal'],
    maskedSecret: ['messages.maskedSecret', 'secret'],
    maskedUnclassified: ['messages.maskedUnclassified', 'nobody has said what it is'],
    maskedSchemaUnknown: ['messages.maskedSchemaUnknown', 'this host does not know its format'],
    // Failures
    tooLong: ['messages.tooLong', 'This takes too long. Look for something else, such as a later time.'],
    gone: [
      'messages.gone',
      'No outbox holds this message. One that has been sent is deleted after 14 days.',
    ],
    queryInvalid: ['messages.queryInvalid', 'No message can be like that. Change what you look for.'],
    auditUnavailable: [
      'messages.auditUnavailable',
      'The look could not be recorded in the audit log, so nothing is shown. Try again in a moment.',
    ],
  },
  // License / quota
  license: {
    title: ['license.title', 'License / Quota'],
    subtitle: [
      'license.subtitle',
      'Installation-level tenant quota and license admission status.',
    ],
    installationId: ['license.installationId', 'Installation'],
    quotaUsage: ['license.quotaUsage', 'Tenant quota'],
    licenseStatus: ['license.licenseStatus', 'License status'],
    expiresAt: ['license.expiresAt', 'Expires at'],
    updatedAt: ['license.updatedAt', 'Updated'],
    admissionState: ['license.admissionState', 'Tenant admission'],
    canCreate: ['license.canCreate', 'Can create tenant'],
    cannotCreate: ['license.cannotCreate', 'Creation blocked'],
  },
  // Tenant
  // A tenant goes out of use, and comes back
  tenantStatus: {
    disable: ['tenantStatus.disable', 'Disable'],
    disableTitle: ['tenantStatus.disableTitle', 'Disable {{name}}'],
    disableEffect: [
      'tenantStatus.disableEffect',
      'This works at once: nobody of this tenant gets in any more, whoever is in is signed out, and what they have not sent yet is lost. All data stays, and you can restore the tenant later. Its place in the quota is free for another one.',
    ],
    disableReason: ['tenantStatus.disableReason', 'Why it is disabled'],
    disabled: ['tenantStatus.disabled', '{{name}} is disabled, and nobody of it gets in any more.'],
    restore: ['tenantStatus.restore', 'Restore'],
    restoreTitle: ['tenantStatus.restoreTitle', 'Restore {{name}}'],
    restoreEffect: [
      'tenantStatus.restoreEffect',
      'This works at once: the people of this tenant get in again, with the roles that they had. It needs a place in the quota again; without a free one it is not restored.',
    ],
    restoreReason: ['tenantStatus.restoreReason', 'Why it is restored'],
    restored: ['tenantStatus.restored', '{{name}} is in use again.'],
    reasonHint: [
      'tenantStatus.reasonHint',
      "The tenant's own audit keeps it for good, and its owners and administrators will be able to read it. For example: the contract has ended, ticket 4711. No names, telephone numbers, mail addresses or links.",
    ],
    full: [
      'tenantStatus.full',
      'The quota has no free place, so the tenant has not been restored. Disable another one first, or ask your operators for a larger quota.',
    ],
    notChangeable: [
      'tenantStatus.notChangeable',
      'This tenant waits for its first owner, or is deleted, so nothing has been done. Close this form, and refresh the page.',
    ],
    unrecorded: [
      'tenantStatus.unrecorded',
      'It may have been done, but the audit log does not have it. Change nothing, and press the button again: nothing is done twice.',
    ],
  },
  tenant: {
    listTitle: ['tenant.listTitle', 'Tenants'],
    listSubtitle: ['tenant.listSubtitle', 'Create a tenant, invite its first owner, take a tenant out of use and back.'],
    searchLabel: ['tenant.searchLabel', 'Search tenants'],
    applyFilters: ['tenant.applyFilters', 'Search'],
    summaryTotal: ['tenant.summaryTotal', 'Total tenants'],
    summaryActive: ['tenant.summaryActive', 'In use on this page'],
    summaryDisabled: ['tenant.summaryDisabled', 'Out of use on this page'],
    summaryQuota: ['tenant.summaryQuota', 'Places taken'],
    summaryLicensed: ['tenant.summaryLicensed', 'With a license on this page'],
    colCode: ['tenant.colCode', 'Code'],
    colName: ['tenant.colName', 'Name'],
    colStatus: ['tenant.colStatus', 'Status'],
    colQuota: ['tenant.colQuota', 'Places (whole installation)'],
    colLicense: ['tenant.colLicense', 'License'],
    colDefaults: ['tenant.colDefaults', 'Defaults'],
    defaultLocale: ['tenant.defaultLocale', 'Language: {{value}}'],
    defaultTimezone: ['tenant.defaultTimezone', 'Time zone: {{value}}'],
    defaultTheme: ['tenant.defaultTheme', 'Theme: {{value}}'],
    colCreatedAt: ['tenant.colCreatedAt', 'Created'],
    searchPlaceholder: ['tenant.searchPlaceholder', 'Search by code or name…'],
    filterStatus: ['tenant.filterStatus', 'Filter by status'],
    anyStatus: ['tenant.anyStatus', 'All'],
    statusPending: ['tenant.statusPending', 'Waits for its first owner'],
    statusTrial: ['tenant.statusTrial', 'On trial'],
    statusActive: ['tenant.statusActive', 'In use'],
    statusDisabled: ['tenant.statusDisabled', 'Out of use'],
    statusArchived: ['tenant.statusArchived', 'Archived'],
    statusDeleted: ['tenant.statusDeleted', 'Deleted'],
    // Create tenant
    createBtn: ['tenant.createBtn', 'Create Tenant'],
    createDialogTitle: ['tenant.createDialogTitle', 'Create New Tenant'],
    createIntroIconLabel: ['tenant.createIntroIconLabel', 'Tenant'],
    createIntroTitle: ['tenant.createIntroTitle', 'A tenant for one organization'],
    createIntroBody: ['tenant.createIntroBody', 'The data of every tenant is kept apart; no other tenant sees it.'],
    createPendingActivationNote: [
      'tenant.createPendingActivationNote',
      'A new tenant waits for its first owner: choose “Invite the first owner” in the list. It comes into use, and takes a place, when they accept.',
    ],
    fieldCode: ['tenant.fieldCode', 'Tenant Code'],
    fieldCodeHelper: ['tenant.fieldCodeHelper', '2–64 chars · lowercase letters, digits and hyphens · must start with a letter (e.g. acme-corp)'],
    fieldName: ['tenant.fieldName', 'Display Name'],
    fieldNameHelper: ['tenant.fieldNameHelper', 'The name of the organization, as its people see it when they choose where to go'],
    createSuccess: ['tenant.createSuccess', 'Tenant created successfully'],
    codeExists: ['tenant.codeExists', 'Another tenant has this code already. Choose another one.'],
    codeRequired: ['tenant.codeRequired', 'Tenant code is required'],
    codeInvalid: ['tenant.codeInvalid', 'Code must be 2–64 lowercase letters, digits or hyphens, starting with a letter'],
    nameRequired: ['tenant.nameRequired', 'Display name is required'],
    // Invite the first owner
    invite: ['tenant.invite', 'Invite the first owner'],
    inviteNote: [
      'tenant.inviteNote',
      'They get an e-mail with a link. Once they have set up their login with it, they are the first owner, and the tenant comes into use.',
    ],
    inviteEmail: ['tenant.inviteEmail', 'E-mail'],
    inviteEmailInvalid: ['tenant.inviteEmailInvalid', 'Enter an e-mail address, such as name@example.com.'],
    inviteLocale: ['tenant.inviteLocale', 'Language of the e-mail (optional)'],
    inviteLocaleHint: ['tenant.inviteLocaleHint', 'zh-CN or en-US. Left empty, it is the language of this host.'],
    inviteSend: ['tenant.inviteSend', 'Send the invitation'],
    inviteResend: ['tenant.inviteResend', 'Send it again'],
    inviteRevoke: ['tenant.inviteRevoke', 'Revoke this invitation'],
    inviteSent: ['tenant.inviteSent', 'The invitation has been sent.'],
    inviteRevoked: ['tenant.inviteRevoked', 'The invitation has been revoked.'],
    invitationPending: ['tenant.invitationPending', 'The invitation has been sent, and waits for them. Its link works until {{time}}.'],
    invitationAccepted: ['tenant.invitationAccepted', 'The invitation has been accepted.'],
    invitationExpired: ['tenant.invitationExpired', 'The link of the last invitation works no longer. Invite them, or somebody else, again.'],
    invitationRevoked: ['tenant.invitationRevoked', 'The last invitation has been revoked. Invite them, or somebody else, again.'],
    inviteeNotEligible: [
      'tenant.inviteeNotEligible',
      'This address cannot be invited. It belongs to a platform administrator, who cannot belong to a tenant as well, or its account is locked or disabled. If there is an invitation already, revoke it first. Then invite another address.',
    ],
  },
} as const);

/**
 * Convenience wrapper — looks up a key/fallback tuple via the i18n hook.
 *
 * @example
 *   const tt = makeT(useI18n(I18N_NAMESPACE).t);
 *   tt(I18N_KEYS.dashboard.title); // 'Platform Dashboard' (or translated)
 */
export type I18nTuple = readonly [string, string];

export function makeT(
  t: (key: string, def?: string | Record<string, unknown>) => string,
) {
  return (entry: I18nTuple, vars?: Record<string, unknown>): string => {
    const [key, fallback] = entry;
    if (!vars) {
      return t(key, fallback);
    }
    const translated = t(key, { defaultValue: fallback, interpolation: vars });
    return translated.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (match, name: string) => {
      const value = vars[name];
      return value === undefined || value === null ? match : String(value);
    });
  };
}
