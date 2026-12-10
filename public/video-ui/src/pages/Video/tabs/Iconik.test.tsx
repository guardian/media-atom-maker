import '@testing-library/jest-dom';
import { render, screen } from '@testing-library/react';
import React from 'react';
import { Tab, TabList, Tabs } from 'react-tabs';
import { blankVideoData } from '../../../constants/blankVideoData';
import { getIconikItemById } from '../../../services/IconikApi';
import { IconikData } from '../../../services/VideosApi';
import { IconikTabPanel } from './Iconik';

jest.mock('../../../services/IconikApi');

const lookupIconikItem = jest.mocked(getIconikItemById);

function renderIconikTab(iconikData?: IconikData) {
  return render(
    <Tabs>
      <TabList>
        <Tab>Iconik</Tab>
      </TabList>
      <IconikTabPanel video={{ ...blankVideoData, iconikData }} />
    </Tabs>
  );
}

beforeEach(() => {
  lookupIconikItem.mockReset();
  lookupIconikItem.mockImplementation(async (id, itemType) => ({
    id,
    title: `${itemType} title`,
    workingGroupId: 'working-group-id',
    commissionId: 'commission-id',
    status: 'active'
  }));
});

it('displays the supplied hierarchy and separate project and placeholder links', async () => {
  renderIconikTab({
    workingGroupId: 'working-group-id',
    commissionId: 'commission-id',
    projectId: 'project-id',
    masterPlaceholderId: 'placeholder-asset-id'
  });

  expect(await screen.findByText('working-groups title')).toBeInTheDocument();
  expect(await screen.findByText('commissions title')).toBeInTheDocument();
  expect(await screen.findByText('projects title')).toBeInTheDocument();
  expect(lookupIconikItem).toHaveBeenCalledWith(
    'working-group-id',
    'working-groups'
  );
  expect(lookupIconikItem).toHaveBeenCalledWith('commission-id', 'commissions');
  expect(lookupIconikItem).toHaveBeenCalledWith('project-id', 'projects');
  expect(
    screen.getByRole('link', { name: /Open project in Iconik/ })
  ).toHaveAttribute('href', 'https://app.iconik.io/collection/project-id');
  const assetLink = screen.getByRole('link', {
    name: /Open asset in Iconik/
  });
  expect(assetLink).toHaveAttribute(
    'href',
    'https://app.iconik.io/asset/placeholder-asset-id'
  );
  expect(assetLink).toHaveAttribute('target', '_blank');
  expect(assetLink).toHaveAttribute('rel', 'noopener noreferrer');
});

it.each([undefined, {}, { masterPlaceholderId: '' }])(
  'does not display an asset link without a placeholder ID (%j)',
  iconikData => {
    renderIconikTab(iconikData);

    expect(
      screen.queryByRole('link', { name: /Open asset in Iconik/ })
    ).not.toBeInTheDocument();
  }
);

it('links to the placeholder even without a project association', () => {
  renderIconikTab({ masterPlaceholderId: 'placeholder-asset-id' });

  expect(
    screen.getByRole('link', { name: /Open asset in Iconik/ })
  ).toHaveAttribute('href', 'https://app.iconik.io/asset/placeholder-asset-id');
  expect(
    screen.queryByRole('link', { name: /Open project in Iconik/ })
  ).not.toBeInTheDocument();
});
