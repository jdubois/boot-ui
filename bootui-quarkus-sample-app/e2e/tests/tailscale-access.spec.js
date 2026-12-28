// @ts-check
import {expect, test} from './fixtures.js'
import {registerTailscaleAccessTests} from '../../../bootui-spring-sample-app/e2e/scenarios/tailscale-access.js'

registerTailscaleAccessTests(test, expect)
