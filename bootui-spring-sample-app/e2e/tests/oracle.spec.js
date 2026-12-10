import {expect, test} from '@playwright/test'
import {registerOracleTests} from '../scenarios/oracle.js'

registerOracleTests(test, expect)
