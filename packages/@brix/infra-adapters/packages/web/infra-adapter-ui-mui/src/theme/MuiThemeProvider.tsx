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
 * @file MUI Theme Provider
 * @description Material UI theme provider and token utilities.
 *              Bridges UIAdapter ThemeTokens to MUI Theme system.
 * @module @brix-sdk/infra-adapter-ui-mui/theme/MuiThemeProvider
 * @version 3.1.0
 *
 * [Design Principles]
 * - Converts ThemeTokens to MUI createTheme format
 * - Supports light and dark modes
 * - Provides theme context for all MUI components
 * - CssBaseline for consistent cross-browser defaults
 *
 * [Architectural Position - v3.0.4 Blueprint]
 * This is part of the theme system in infra-adapters layer.
 * Shell layer wraps the application with this provider.
 */

import type { FC } from 'react';
import { useMemo, createContext, useContext, useState } from 'react';
import {
  ThemeProvider as MuiThemeProvider_,
  createTheme,
  type Theme,
} from '@mui/material/styles';
import CssBaseline from '@mui/material/CssBaseline';
import type {
  ThemeTokens,
  ThemeProviderProps,
} from '@brix-sdk/runtime-sdk-api-web';
import {
  BRIX_LIGHT_THEME_TOKENS,
  BRIX_DARK_THEME_TOKENS,
} from '@brix-sdk/platform-design-tokens';
import { Styles } from '../internal/Styles';

// ============================================================================
// Theme Context
// ============================================================================

/**
 * Theme Mode Context
 *
 * <p>Provides access to current theme mode and toggle function.</p>
 */
interface ThemeModeContextValue {
  mode: 'light' | 'dark';
  toggleMode: () => void;
}

const ThemeModeContext = createContext<ThemeModeContextValue>({
  mode: 'light',
  toggleMode: () => {},
});

/**
 * Hook to access theme mode controls
 *
 * @returns Current mode and toggle function
 */
export function useThemeMode(): ThemeModeContextValue {
  return useContext(ThemeModeContext);
}

// ============================================================================
// Theme Creation
// ============================================================================

/**
 * Creates MUI Theme from ThemeTokens
 *
 * <p>Converts the UIAdapter ThemeTokens format to MUI's createTheme options.
 * This bridges the abstraction layer between our token system and MUI.</p>
 *
 * @param tokens - ThemeTokens from UIAdapter contract
 * @param mode - Theme mode (light or dark)
 * @returns MUI Theme object
 */
export function createMuiTheme(tokens: ThemeTokens, mode: 'light' | 'dark'): Theme {
  const fields = {
    small: { height: tokens.controlHeightSmall, fontSize: tokens.fontSizeSmall },
    medium: { height: tokens.controlHeightMedium, fontSize: tokens.fontSizeMedium },
    large: { height: tokens.controlHeightLarge, fontSize: tokens.fontSizeLarge },
  };
  const labelLineHeight = 1.4375;
  // A label lies in the middle of its empty field. On the border it is as large as any small text: three quarters of
  // its size, as MUI has it, is too small for Chinese.
  const fieldLabel = ({ height, fontSize }: { height: number; fontSize: number }) => ({
    fontSize,
    transform: `translate(14px, ${(height - fontSize * labelLineHeight) / 2}px) scale(1)`,
    '&.MuiInputLabel-shrink': {
      transform: `translate(14px, -9px) scale(${tokens.fontSizeSmall / fontSize})`,
      maxWidth: `calc(${(100 * fontSize) / tokens.fontSizeSmall}% - 32px)`,
    },
  });
  const fieldRoot = ({ height, fontSize }: { height: number; fontSize: number }) => ({ minHeight: height, fontSize });
  const fieldInput = ({ height }: { height: number }) => ({ height, lineHeight: `${height}px` });

  return createTheme({
    palette: {
      mode,
      primary: {
        main: tokens.primary,
        light: tokens.primaryLight,
        dark: tokens.primaryDark,
        contrastText: tokens.primaryContrastText,
      },
      secondary: {
        main: tokens.secondary,
        light: tokens.secondaryLight,
        dark: tokens.secondaryDark,
        contrastText: tokens.secondaryContrastText,
      },
      error: {
        main: tokens.error,
      },
      warning: {
        main: tokens.warning,
      },
      info: {
        main: tokens.info,
      },
      success: {
        main: tokens.success,
      },
      background: {
        default: tokens.background,
        paper: tokens.paper,
      },
      text: {
        primary: tokens.textPrimary,
        secondary: tokens.textSecondary,
        disabled: tokens.textDisabled,
      },
      divider: tokens.divider,
    },
    shape: {
      borderRadius: tokens.borderRadiusMedium,
    },
    typography: {
      fontFamily: tokens.fontFamily,
      fontSize: tokens.fontSizeMedium,
      button: {
        fontSize: tokens.fontSizeMedium,
      },
      body1: {
        fontSize: tokens.fontSizeMedium,
      },
      body2: {
        fontSize: tokens.fontSizeMedium,
      },
    },
    components: {
      // Customize default MUI components for consistency
      MuiButton: {
        styleOverrides: {
          root: {
            textTransform: 'none', // Disable uppercase transform
            borderRadius: tokens.borderRadiusMedium,
          },
          sizeSmall: {
            minHeight: tokens.controlHeightSmall,
          },
          sizeMedium: {
            minHeight: tokens.controlHeightMedium,
          },
          sizeLarge: {
            minHeight: tokens.controlHeightLarge,
          },
        },
      },
      MuiTextField: {
        defaultProps: {
          variant: 'outlined',
          size: 'medium',
        },
      },
      MuiInputLabel: {
        styleOverrides: {
          outlined: {
            lineHeight: labelLineHeight,
            ...fieldLabel(fields.medium),
            '&.MuiInputLabel-sizeSmall': fieldLabel(fields.small),
            '&.MuiInputLabel-sizeLarge': fieldLabel(fields.large),
          },
        },
      },
      MuiOutlinedInput: {
        styleOverrides: {
          root: {
            borderRadius: tokens.borderRadiusMedium,
            alignItems: 'center',
            ...fieldRoot(fields.medium),
            '&.MuiInputBase-sizeSmall': fieldRoot(fields.small),
            '&.MuiInputBase-sizeLarge': fieldRoot(fields.large),
            // A phone zooms in on a field whose text is smaller, and stays so.
            '@media (pointer: coarse)': {
              '&, &.MuiInputBase-sizeSmall, &.MuiInputBase-sizeLarge': { fontSize: 16 },
            },
            '&.MuiInputBase-multiline': {
              alignItems: 'flex-start',
              paddingTop: 10,
              paddingBottom: 10,
            },
          },
          input: {
            paddingTop: 0,
            paddingBottom: 0,
            ...fieldInput(fields.medium),
            boxSizing: 'border-box',
            '.MuiInputBase-sizeSmall > &': fieldInput(fields.small),
            '.MuiInputBase-sizeLarge > &': fieldInput(fields.large),
            '.MuiInputBase-multiline > &': {
              height: 'auto',
              lineHeight: 1.5,
              paddingTop: 0,
              paddingBottom: 0,
            },
          },
          // The gap in the border, as wide as the label that lies in it.
          notchedOutline: {
            '& > legend': { fontSize: tokens.fontSizeSmall },
          },
        },
      },
      MuiAutocomplete: {
        styleOverrides: {
          root: {
            // As high as any other field.
            '& .MuiOutlinedInput-root, & .MuiOutlinedInput-root.MuiInputBase-sizeSmall': {
              paddingTop: 0,
              paddingBottom: 0,
              '& .MuiAutocomplete-input': { paddingTop: 0, paddingBottom: 0 },
            },
            '& .MuiAutocomplete-tag': { marginTop: 6, marginBottom: 6 },
            '& .MuiInputBase-sizeSmall .MuiAutocomplete-tag': { marginTop: 4, marginBottom: 4 },
          },
        },
      },
      MuiInputBase: {
        styleOverrides: {
          root: {
            fontSize: tokens.fontSizeMedium,
            alignItems: 'center',
          },
          input: {
            '&::placeholder': {
              lineHeight: 'inherit',
            },
          },
        },
      },
      MuiCard: {
        styleOverrides: {
          root: {
            borderRadius: tokens.borderRadiusLarge,
          },
        },
      },
      // Below every dialog, drawer, popover and list. One that closes is on the page until its animation ends, and the
      // second press of a double click would do once more what the first one has done.
      MuiModal: {
        styleOverrides: {
          root: { variants: [{ props: { open: false }, style: { pointerEvents: 'none' } }] },
        },
      },
      MuiDialog: {
        styleOverrides: {
          paper: {
            borderRadius: tokens.borderRadiusLarge,
          },
        },
      },
    },
  });
}

// ============================================================================
// Current Theme Tokens State
// ============================================================================

/**
 * Global state for current theme tokens
 *
 * <p>Used by getMuiThemeTokens() to return the active tokens.
 * Updated when MuiThemeProvider renders with different props.</p>
 */
let currentThemeTokens: ThemeTokens = BRIX_LIGHT_THEME_TOKENS;
let currentThemeMode: 'light' | 'dark' = 'light';

/**
 * Get Current Theme Tokens
 *
 * <p>Returns the currently active theme tokens.
 * This is used by components that need direct token access.</p>
 *
 * @returns Current ThemeTokens
 */
export function getMuiThemeTokens(): ThemeTokens {
  return currentThemeTokens;
}

/**
 * Get Current Theme Mode
 *
 * <p>Returns the current theme mode ('light' or 'dark').
 * Useful for conditional styling based on active mode.</p>
 *
 * @returns Current theme mode
 */
export function getMuiThemeMode(): 'light' | 'dark' {
  return currentThemeMode;
}

// ============================================================================
// Theme Provider Component
// ============================================================================

/**
 * Extended Theme Provider Props
 *
 * <p>Adds custom token override capability.</p>
 */
interface MuiThemeProviderPropsExtended extends ThemeProviderProps {
  /**
   * Custom theme tokens override
   *
   * <p>If provided, these tokens are used instead of defaults.</p>
   */
  tokens?: Partial<ThemeTokens>;
}

/**
 * MUI Theme Provider Component
 *
 * <p>Material UI implementation of ThemeProviderProps from UIAdapter contract.
 * Wraps the application with MUI theme context and CSS baseline.</p>
 *
 * <h3>Features:</h3>
 * <ul>
 *   <li>Light and dark mode support</li>
 *   <li>CSS baseline for consistent defaults</li>
 *   <li>Theme token customization</li>
 *   <li>Theme mode toggle via context</li>
 * </ul>
 *
 * <h3>Usage:</h3>
 * <p>This provider is typically used at the Host layer application root.
 * Shell layer components receive theme via MUI's useTheme hook.</p>
 *
 * @example
 * ```tsx
 * // Basic usage
 * <MuiThemeProvider theme="light">
 *   <App />
 * </MuiThemeProvider>
 *
 * // Dark mode
 * <MuiThemeProvider theme="dark">
 *   <App />
 * </MuiThemeProvider>
 *
 * // With custom tokens
 * <MuiThemeProvider
 *   theme="light"
 *   tokens={{ primary: '#7c3aed' }}
 * >
 *   <App />
 * </MuiThemeProvider>
 * ```
 *
 * @param props - Theme provider props including children and mode
 * @returns MUI ThemeProvider wrapped application
 */
export const MuiThemeProvider: FC<MuiThemeProviderPropsExtended> = ({
  children,
  theme: wanted = 'light',
  tokens: customTokens,
}) => {
  const [mode, setMode] = useState(wanted);
  const [followed, setFollowed] = useState(wanted);

  // The page may switch by a button; when the host gives another theme, the host's counts.
  if (followed !== wanted) {
    setFollowed(wanted);
    setMode(wanted);
  }

  // Toggle function for theme mode
  const toggleMode = useMemo(
    () => () => {
      setMode((prev) => (prev === 'light' ? 'dark' : 'light'));
    },
    []
  );

  // Build final tokens based on mode and custom overrides
  const tokens = useMemo(() => {
    const baseTokens = mode === 'light' ? BRIX_LIGHT_THEME_TOKENS : BRIX_DARK_THEME_TOKENS;
    const merged = customTokens ? { ...baseTokens, ...customTokens } : baseTokens;
    
    // Update global state for getMuiThemeTokens()
    currentThemeTokens = merged;
    currentThemeMode = mode;
    
    return merged;
  }, [mode, customTokens]);

  // Create MUI theme from tokens
  const muiTheme = useMemo(() => createMuiTheme(tokens, mode), [tokens, mode]);

  // Context value for theme mode access
  const contextValue = useMemo(
    () => ({ mode, toggleMode }),
    [mode, toggleMode]
  );

  return (
    <ThemeModeContext.Provider value={contextValue}>
      <Styles>
        <MuiThemeProvider_ theme={muiTheme}>
          <CssBaseline />
          {children}
        </MuiThemeProvider_>
      </Styles>
    </ThemeModeContext.Provider>
  );
};

export default MuiThemeProvider;
