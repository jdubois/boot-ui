// @ts-check
import {expect, test} from './fixtures.js'
import {registerTailscaleAccessTests} from '../scenarios/tailscale-access.js'

registerTailscaleAccessTests(test, expect)
