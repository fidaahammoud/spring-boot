// Table helper: connects a list to Material table sorting and pagination.

import { Signal, effect } from '@angular/core';
import { MatPaginator } from '@angular/material/paginator';
import { MatSort } from '@angular/material/sort';
import { MatTableDataSource } from '@angular/material/table';

/**
 * A MatTableDataSource fed by a signal (rows already searched/filtered by the page) and wired to
 * the view's sort header and paginator once they exist. Must be called in an injection context.
 */
export function signalTableSource<T>(
  rows: Signal<readonly T[]>,
  sort: Signal<MatSort | undefined>,
  paginator: Signal<MatPaginator | undefined>,
  sortValue?: (row: T, column: string) => string | number,
): MatTableDataSource<T> {
  const source = new MatTableDataSource<T>([]);
  if (sortValue) source.sortingDataAccessor = sortValue;
  effect(() => {
    source.data = [...rows()];
  });
  effect(() => {
    source.sort = sort() ?? null;
    source.paginator = paginator() ?? null;
  });
  return source;
}

export const PAGE_SIZES = [10, 25, 50];
