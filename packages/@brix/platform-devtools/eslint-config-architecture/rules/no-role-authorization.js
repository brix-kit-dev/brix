/**
 * ESLint Rule: no-role-authorization
 *
 * UI code shows, hides and guards content on permission codes, never on a role name (super-admin
 * BRX-SA-AUTH-006, multi-tenant T-29, frontend BRX-FE-ROUTE-002; standard-link plan queue item 5,
 * D121). The SDK's role checks are deprecated since 3.3.0 and go in 4.0.0; this rule keeps new code
 * from using them in the meantime.
 *
 * [Detection]
 * A call to, or a reference of, `hasRole`, `hasAnyRole` or `hasAllRoles`, whatever object holds it:
 * `auth.hasRole('ADMIN')`, `auth.hasAnyRole?.(roles)`, `roles.some(auth.hasRole)`, a function of
 * that name taken out of an object (`const { hasRole } = useAuth()`) and its call.
 * Declaring such a method or property, as an implementation or a test double does, is not a use.
 *
 * [Correct Migration]
 * ```tsx
 * auth.hasRole('ADMIN')                  // -> auth.hasPermission('booking:manage')
 * const { hasRole } = useAuth()          // -> const { hasPermission } = useAuth()
 * ```
 *
 * @type {import('eslint').Rule.RuleModule}
 */
'use strict';

const ROLE_CHECKS = new Set(['hasRole', 'hasAnyRole', 'hasAllRoles']);
const BASIS = '[BRX-SA-AUTH-006 / T-29 / BRX-FE-ROUTE-002]';

/** The name a member expression reads: `obj.name`, `obj?.name` or `obj['name']`. */
function memberName(node) {
  if (!node.computed && node.property.type === 'Identifier') {
    return node.property.name;
  }
  if (node.computed && node.property.type === 'Literal' && typeof node.property.value === 'string') {
    return node.property.value;
  }
  return null;
}

module.exports = {
  meta: {
    type: 'problem',
    docs: {
      description: 'Authorize on permission codes, never on a role name: no hasRole, hasAnyRole or hasAllRoles.',
      category: 'Architecture',
      recommended: true,
    },
    messages: {
      roleCheck: `${BASIS} '{{name}}' authorizes on a role name; it is deprecated since 3.3.0 and removed in 4.0.0. ` +
        'Check a permission code with hasPermission, hasAnyPermission or hasAllPermissions.',
    },
    schema: [],
  },

  create(context) {
    return {
      MemberExpression(node) {
        const name = memberName(node);
        if (!ROLE_CHECKS.has(name)) {
          return;
        }
        // `auth.hasRole = () => true` defines the method, like a test double does.
        if (node.parent && node.parent.type === 'AssignmentExpression' && node.parent.left === node) {
          return;
        }
        context.report({ node, messageId: 'roleCheck', data: { name } });
      },

      // `const { hasRole } = useAuth()` takes the check out of the object it lives on.
      'ObjectPattern > Property'(node) {
        if (!node.computed && node.key.type === 'Identifier' && ROLE_CHECKS.has(node.key.name)) {
          context.report({ node, messageId: 'roleCheck', data: { name: node.key.name } });
        }
      },

      CallExpression(node) {
        if (node.callee.type === 'Identifier' && ROLE_CHECKS.has(node.callee.name)) {
          context.report({ node, messageId: 'roleCheck', data: { name: node.callee.name } });
        }
      },
    };
  },
};
