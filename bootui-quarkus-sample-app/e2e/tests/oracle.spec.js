import {expect, test} from '@playwright/test'
import {registerOracleTests} from '../../../bootui-spring-sample-app/e2e/scenarios/oracle.js'

registerOracleTests(test, expect)
