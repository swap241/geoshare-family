import assert from 'node:assert/strict';
import { test } from 'node:test';

import { geofencesOf } from '../public/lib/geofences.js';

test('keeps valid zone_1..zone_5 docs, clamps radius, and drops invalid entries', () => {
    const parsed = geofencesOf([
        {
            id: 'zone_2',
            data: {
                name: '  School  ',
                latitude: 37.7,
                longitude: -122.4,
                radiusMetres: 9_999,
                enabled: false,
            },
        },
        {
            id: 'zone_1',
            data: { name: 'Home', latitude: 37.8, longitude: -122.5, radiusMetres: 50 },
        },
        { id: 'zone_6', data: { name: 'Bad', latitude: 1, longitude: 1, radiusMetres: 150 } },
        { id: 'zone_3', data: { name: '   ', latitude: 1, longitude: 1, radiusMetres: 150 } },
        { id: 'zone_4', data: { name: 'OOB', latitude: 95, longitude: 1, radiusMetres: 150 } },
        {
            id: 'zone_5',
            data: { name: 'NaN', latitude: 1, longitude: 1, radiusMetres: Number.NaN },
        },
        null,
        { id: 'zone_3' },
    ]);

    assert.deepEqual(parsed, [
        {
            id: 'zone_1',
            name: 'Home',
            latitude: 37.8,
            longitude: -122.5,
            radiusMetres: 100,
            enabled: true,
        },
        {
            id: 'zone_2',
            name: 'School',
            latitude: 37.7,
            longitude: -122.4,
            radiusMetres: 2_000,
            enabled: false,
        },
    ]);
});
