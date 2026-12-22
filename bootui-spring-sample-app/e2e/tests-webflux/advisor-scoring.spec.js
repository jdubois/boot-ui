// @ts-check
import {expect, test} from '@playwright/test'
import {registerAdvisorScoringTests} from '../scenarios/advisor-scoring.js'
import {registerBuildTests} from '../scenarios/build.js'

registerAdvisorScoringTests(test, expect)
registerBuildTests(test, expect)
