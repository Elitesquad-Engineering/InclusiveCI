// The scanner's registered state preparations and keyboard scenarios. assertRegistriesComplete checks them against
// the trusted manifest before any build or browser launch.
import type { Registries } from './registry.ts';
import { SCENARIOS } from './scenarios/index.ts';
import { PREPARATIONS } from './states.ts';

export const DEFAULT_REGISTRIES: Registries = Object.freeze({ preparations: PREPARATIONS, scenarios: SCENARIOS });
