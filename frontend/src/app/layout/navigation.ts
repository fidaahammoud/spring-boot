// Items of the side menu (label, icon, link).

export interface NavItem {
  label: string;
  icon: string;
  link: string;
  exact?: boolean;
}

export const NAV_ITEMS: readonly NavItem[] = [
  { label: 'Dashboard', icon: 'space_dashboard', link: '/dashboard', exact: true },
  { label: 'Orders', icon: 'receipt_long', link: '/orders' },
  { label: 'Customers', icon: 'group', link: '/customers' },
  { label: 'Accounts', icon: 'account_balance_wallet', link: '/accounts' },
  { label: 'Products', icon: 'inventory_2', link: '/products' },
];
