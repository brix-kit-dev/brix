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
import type { FC, MouseEventHandler, ReactNode } from 'react';
import Card from '@mui/material/Card';
import CardActionArea from '@mui/material/CardActionArea';
import CardActions from '@mui/material/CardActions';
import CardContent from '@mui/material/CardContent';
import CardHeader from '@mui/material/CardHeader';
import type { CardProps } from '@brix-sdk/runtime-sdk-api-web';

/** One without a title and a footer is only the card: its content decides about the space around it. */
export const MuiCard: FC<CardProps> = ({
  title,
  subtitle,
  elevation = 1,
  hoverable = false,
  bordered = false,
  onClick,
  headerActions,
  footer,
  style,
  className,
  children,
}) => {
  const hasHeader = Boolean(title || subtitle || headerActions);
  const content: ReactNode = (
    <>
      {hasHeader && (
        <CardHeader
          title={title}
          subheader={subtitle}
          action={headerActions}
          slotProps={{ title: { variant: 'h6', component: 'h2' }, subheader: { variant: 'body2', component: 'div' } }}
        />
      )}
      {children && (hasHeader || footer ? <CardContent>{children}</CardContent> : children)}
      {footer && <CardActions>{footer}</CardActions>}
    </>
  );

  return (
    <Card
      {...(bordered ? { variant: 'outlined' } : { elevation })}
      style={style}
      className={className}
      sx={hoverable ? { transition: 'box-shadow 0.2s, transform 0.1s', '&:hover': { boxShadow: 4, transform: 'translateY(-2px)' } } : undefined}
    >
      {onClick ? (
        // Not the element `button`: a page may have other buttons in the header.
        <CardActionArea
          component="div"
          onClick={onClick as unknown as MouseEventHandler}
          sx={{ display: 'flex', flexDirection: 'column', alignItems: 'stretch', height: '100%' }}
        >
          {content}
        </CardActionArea>
      ) : content}
    </Card>
  );
};

export default MuiCard;
